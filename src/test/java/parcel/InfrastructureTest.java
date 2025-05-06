package parcel;
import org.junit.jupiter.api.Test;
import software.amazon.awscdk.*;
import software.amazon.awscdk.assertions.Template;
import software.amazon.awscdk.services.s3.*;
import software.amazon.awscdk.services.sqs.*;
import software.amazon.awscdk.services.ecs.*;
import software.amazon.awscdk.services.lambda.*;
import software.amazon.awscdk.services.lambda.eventsources.SqsEventSource;
import software.amazon.awscdk.services.s3.notifications.SqsDestination;
import java.util.List;
import java.util.Map;

class InfrastructureTest {
    @Test void synth(){
        var app=new App(AppProps.builder().outdir("target/cdk.out").analyticsReporting(false).build());
        var stack=new Stack(app,"Parcel");
        var bucket=Bucket.Builder.create(stack,"Storage").blockPublicAccess(BlockPublicAccess.BLOCK_ALL)
            .encryption(BucketEncryption.S3_MANAGED).enforceSsl(true).versioned(true)
            .lifecycleRules(List.of(LifecycleRule.builder().abortIncompleteMultipartUploadAfter(Duration.days(1)).build())).build();
        var dead=new software.amazon.awscdk.services.sqs.Queue(stack,"Failures");
        var jobs=software.amazon.awscdk.services.sqs.Queue.Builder.create(stack,"Jobs")
            .visibilityTimeout(Duration.seconds(120)).deadLetterQueue(DeadLetterQueue.builder().queue(dead).maxReceiveCount(4).build()).build();
        bucket.addEventNotification(EventType.OBJECT_CREATED,new SqsDestination(jobs));
        var worker=Function.Builder.create(stack,"MetadataWorker")
            .runtime(software.amazon.awscdk.services.lambda.Runtime.PYTHON_3_13).handler("index.handle")
            .timeout(Duration.seconds(15))
            .code(Code.fromInline("""
                import boto3,json,urllib.parse
                def handle(event,ctx):
                    client=boto3.client('s3')
                    for msg in event['Records']:
                        for row in json.loads(msg['body']).get('Records',[]):
                            info=row['s3']
                            key=urllib.parse.unquote_plus(info['object']['key'])
                            client.head_object(Bucket=info['bucket']['name'],Key=key)
                """)).build();
        worker.addEventSource(new SqsEventSource(jobs));
        bucket.grantRead(worker);
        new CfnCluster(stack,"Cluster");
        var task=FargateTaskDefinition.Builder.create(stack,"UploadTask").cpu(256).memoryLimitMiB(512).build();
        var image=new CfnParameter(stack,"Image",CfnParameterProps.builder().type("String").build());
        task.addContainer("Api",ContainerDefinitionOptions.builder().image(ContainerImage.fromRegistry(image.getValueAsString()))
            .portMappings(List.of(PortMapping.builder().containerPort(8080).build())).build());
        bucket.grantPut(task.getTaskRole());
        var template=Template.fromStack(stack);
        template.resourceCountIs("AWS::SQS::Queue",2);
        template.resourceCountIs("AWS::ECS::TaskDefinition",1);
        template.resourceCountIs("AWS::Lambda::EventSourceMapping",1);
        template.hasResourceProperties("AWS::S3::Bucket",Map.of("PublicAccessBlockConfiguration",
                Map.of("BlockPublicAcls",true,"BlockPublicPolicy",true,"IgnorePublicAcls",true,"RestrictPublicBuckets",true)));
        app.synth();
    }
}
