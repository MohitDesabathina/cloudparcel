package parcel;

import java.net.URI;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.io.*;
import java.time.Duration;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import java.util.*;
import com.adobe.testing.s3mock.S3MockApplication;
import org.apache.catalina.connector.Connector;
import org.elasticmq.rest.sqs.*;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.sqs.SqsClient;

/** No account or default credential chain. Both emulators are bound locally. */
final class LocalCloud implements AutoCloseable {
    static class Bind {
        @Bean static BeanPostProcessor bindLocal(){
            return new BeanPostProcessor(){
                @Override public Object postProcessBeforeInitialization(Object bean,String name){
                    if(bean instanceof Connector connector) connector.setProperty("address","127.0.0.1");
                    return bean;
                }
            };
        }
    }
    static final String BUCKET="local-parcels";
    ConfigurableApplicationContext context;
    SQSRestServer queue;
    SqsClient sqs;
    S3Client s3;
    String url;
    private boolean closed;

    static URI endpoint(int port){
        if(port<1 || port>65535)throw new IllegalArgumentException("Invalid emulator port");
        return URI.create("http://127.0.0.1:"+port);
    }

    static void checkEndpoint(URI uri,int port){
        if(!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost()) ||
                uri.getPort()!=port || uri.getRawUserInfo()!=null || uri.getRawFragment()!=null)
            throw new SecurityException("Nonlocal SDK request");
    }

    private static ClientOverrideConfiguration options(int port){
        return ClientOverrideConfiguration.builder()
            .apiCallTimeout(Duration.ofSeconds(45))
            .apiCallAttemptTimeout(Duration.ofSeconds(15))
            .addExecutionInterceptor(new ExecutionInterceptor(){
                @Override public void beforeTransmission(Context.BeforeTransmission c, ExecutionAttributes attributes){
                    checkEndpoint(c.httpRequest().getUri(),port);
                }
            }).build();
    }

    LocalCloud(Path root){
        try{
            context=new SpringApplicationBuilder(S3MockApplication.class,Bind.class)
                .run("--server.address=127.0.0.1","--server.port=0","--http.port=0","--server.ssl.enabled=false",
                     "--spring.main.banner-mode=off","--logging.level.root=WARN",
                     "--com.adobe.testing.s3mock.store.root="+root.toAbsolutePath(),
                     "--com.adobe.testing.s3mock.store.retain-files-on-exit=true");
            int port=((WebServerApplicationContext)context).getWebServer().getPort();
            var credentials=StaticCredentialsProvider.create(AwsBasicCredentials.create("local","local"));
            s3=S3Client.builder().endpointOverride(endpoint(port)).overrideConfiguration(options(port))
                .credentialsProvider(credentials).region(Region.US_EAST_1).forcePathStyle(true)
                .serviceConfiguration(b->b.chunkedEncodingEnabled(false)).build();
            if(s3.listBuckets().buckets().stream().noneMatch(b->BUCKET.equals(b.name())))
                s3.createBucket(b->b.bucket(BUCKET));
            queue=SQSRestServerBuilder.withInterface("127.0.0.1").withDynamicPort().start();
            int qp=queue.waitUntilStarted().localAddress().getPort();
            sqs=SqsClient.builder().endpointOverride(endpoint(qp)).overrideConfiguration(options(qp))
                .credentialsProvider(credentials).region(Region.US_EAST_1).build();
            // ElasticMQ may advertise its nominal host. Keep only the local queue path.
            URI advertised=URI.create(sqs.createQueue(b->b.queueName("scan")).queueUrl());
            String path=advertised.getRawPath();
            if(path==null || !path.matches("/(?:[A-Za-z0-9_-]+/)*scan"))
                throw new IllegalStateException("Invalid local queue path");
            url=endpoint(qp)+path;
        }catch(RuntimeException|Error failure){
            try{close();}catch(RuntimeException|Error cleanup){failure.addSuppressed(cleanup);}
            throw failure;
        }
    }

    static void validateKey(String key){
        if(key==null || !key.matches("[A-Za-z0-9_-]{1,128}"))throw new IllegalArgumentException("Invalid object key");
    }

    static List<Long> sizes(List<Path> parts){
        if(parts==null || parts.isEmpty() || parts.size()>(Transfers.MAX+Transfers.PART-1)/Transfers.PART)
            throw new IllegalArgumentException("Invalid part count");
        var lengths=new ArrayList<Long>();
        long total=0;
        try{
            for(Path path:parts){
                var attributes=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                long size=attributes.size();
                if(!attributes.isRegularFile() || size<1 || size>Transfers.PART ||
                        (lengths.size()+1<parts.size() && size!=Transfers.PART))
                    throw new IllegalArgumentException("Invalid part shape");
                total+=size;
                if(total>Transfers.MAX)throw new IllegalArgumentException("Oversized multipart object");
                lengths.add(size);
            }
        }catch(IOException e){throw new UncheckedIOException("Part unavailable",e);}
        return lengths;
    }

    private static InputStream open(Path path,long expected){
        try{
            var stream=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS);
            try{
                if(Files.size(path)!=expected)throw new IOException("Part changed while uploading");
                return stream;
            }catch(IOException|RuntimeException failure){
                stream.close();
                throw failure;
            }
        }catch(IOException e){throw new UncheckedIOException(e);}
    }

    private static final class PartBody implements software.amazon.awssdk.http.ContentStreamProvider, Closeable {
        final Path path;
        final long length;
        InputStream current;
        PartBody(Path path,long length){this.path=path;this.length=length;}
        @Override public synchronized InputStream newStream(){
            try{close();}catch(IOException e){throw new UncheckedIOException(e);}
            current=open(path,length);
            return current;
        }
        @Override public synchronized void close()throws IOException{
            if(current!=null)current.close();
            current=null;
        }
    }

    void upload(String key,List<Path> parts){
        validateKey(key);
        if(parts==null)throw new IllegalArgumentException("Missing parts");
        var paths=List.copyOf(parts);
        var lengths=sizes(paths);
        String id=s3.createMultipartUpload(b->b.bucket(BUCKET).key(key)).uploadId();
        var completed=new ArrayList<CompletedPart>();
        try{
            for(Path part:paths){
                int n=completed.size()+1;
                long length=lengths.get(n-1);
                // Each SDK retry gets a fresh stream of exactly the validated length.
                try(var content=new PartBody(part,length)){
                    var body=RequestBody.fromContentProvider(content,length,"application/octet-stream");
                    var result=s3.uploadPart(b->b.bucket(BUCKET).key(key).uploadId(id).partNumber(n),body);
                    if(result.eTag()==null||result.eTag().isBlank())throw new IllegalStateException("Missing part receipt");
                    completed.add(CompletedPart.builder().partNumber(n).eTag(result.eTag()).build());
                }catch(IOException closeFailure){throw new UncheckedIOException(closeFailure);}
            }
            s3.completeMultipartUpload(b->b.bucket(BUCKET).key(key).uploadId(id)
                .multipartUpload(m->m.parts(completed)));
        }catch(RuntimeException|Error failure){
            try{s3.abortMultipartUpload(b->b.bucket(BUCKET).key(key).uploadId(id));}
            catch(RuntimeException cleanup){failure.addSuppressed(cleanup);}
            throw failure;
        }
    }

    static byte[] readObject(InputStream stream, Long length)throws IOException{
        if(length==null||length<1||length>Transfers.MAX)throw new IOException("Invalid object length");
        var bytes=new byte[length.intValue()];
        if(stream.readNBytes(bytes,0,bytes.length)!=bytes.length || stream.read()!=-1)
            throw new IOException("Object length mismatch");
        return bytes;
    }

    byte[] get(String key){
        validateKey(key);
        try(var stream=s3.getObject(b->b.bucket(BUCKET).key(key))){
            try{return readObject(stream,stream.response().contentLength());}
            catch(IOException|RuntimeException failure){
                stream.abort();
                throw failure;
            }
        }catch(IOException failure){throw new UncheckedIOException(failure);}
    }

    void dispatch(String key){
        validateKey(key);
        sqs.sendMessage(b->b.queueUrl(url).messageBody(key));
    }

    @Override public synchronized void close(){
        if(closed)return;
        closed=true;
        // Close all initialized resources even if shutdown of an earlier one fails.
        try(var server=context;var objects=s3;var stopQueue=(RunnableClose)()->{
            if(queue!=null)queue.stopAndWait();
        };var messages=sqs){}
    }
    @FunctionalInterface private interface RunnableClose extends AutoCloseable {
        @Override void close();
    }
}
