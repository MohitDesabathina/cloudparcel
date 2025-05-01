package parcel;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CloudTest {
    @Test void multipart()throws Exception{
        Path root=Files.createTempDirectory(Path.of("target"),"s3-");
        var p=Files.write(root.resolve("part"),new byte[5242880]);
        var tail=Files.writeString(root.resolve("tail"),"abc");
        try(var cloud=new LocalCloud(root.resolve("files"))){
            cloud.upload("sample",List.of(p,tail));
            assertEquals(5242883,cloud.get("sample").length);
            cloud.dispatch("sample");
            assertEquals("sample",cloud.sqs.receiveMessage(b->b.queueUrl(cloud.url)).messages().getFirst().body());
        }
        try(var cloud=new LocalCloud(root.resolve("files"))){
            assertEquals(5242883,cloud.get("sample").length);
            var dir=root.resolve("staging");
            byte[] first=Files.readAllBytes(p),last=Files.readAllBytes(tail);
            byte[] bytes=Arrays.copyOf(first,first.length+last.length);
            Arrays.fill(first,(byte)65);
            System.arraycopy(first,0,bytes,0,first.length);
            System.arraycopy(last,0,bytes,first.length,last.length);
            var clock=java.time.Clock.systemUTC();
            UUID id;
            try(var t=new Transfers(dir,cloud,clock)){
                var f=t.start(bytes.length,Transfers.sha(bytes));id=f.id();
                assertThrows(IllegalArgumentException.class,()->t.put(f.id(),1,Transfers.sha(last),last));
                assertThrows(IllegalArgumentException.class,()->t.put(f.id(),0,"bad",first));
                t.put(id,0,Transfers.sha(first),first);
                assertEquals(1,t.put(id,0,Transfers.sha(first),first).parts().size());
                assertThrows(IllegalStateException.class,()->t.finish(f.id()));
                assertThrows(java.nio.channels.OverlappingFileLockException.class,()->new Transfers(dir,cloud,clock));
            }
            try(var t=new Transfers(dir,cloud,clock)){
                assertEquals(id,t.start(bytes.length,Transfers.sha(bytes)).id());
                t.put(id,1,Transfers.sha(last),last);
                t.finish(id);
                assertThrows(IllegalArgumentException.class,()->t.link(id,60));
                t.scan();
                assertEquals("Clean",t.find(id).state());
                String link=t.link(id,60);
                long end=Long.parseLong(link.split("end=")[1].split("&")[0]);
                String sig=link.split("sig=")[1];
                assertArrayEquals(bytes,t.fetch(id,end,sig));
                assertThrows(SecurityException.class,()->t.fetch(id,end,sig+"0"));
                assertThrows(SecurityException.class,()->t.fetch(id,0,sig));
                if(Boolean.getBoolean("full")){
                    var raw=new ArrayList<String>();
                    raw.add("download_ns");
                    for(int i=0;i<53;i++){
                        String current=t.link(id,120);
                        long until=Long.parseLong(current.split("end=")[1].split("&")[0]);
                        long start=System.nanoTime();
                        var data=t.fetch(id,until,current.split("sig=")[1]);
                        long time=System.nanoTime()-start;
                        assertEquals(bytes.length,data.length);
                        if(i>=3)raw.add(Long.toString(time));
                    }
                    Files.write(Path.of("target/download.csv"),raw);
                }
                byte[] bad="BLOCK_TEST".getBytes();
                UUID rejected=t.start(bad.length,Transfers.sha(bad)).id();
                t.put(rejected,0,Transfers.sha(bad),bad);
                t.finish(rejected);t.scan();
                assertEquals("Rejected",t.find(rejected).state());
                assertThrows(IllegalArgumentException.class,()->t.link(rejected,60));
                for(int i=0;i<3;i++)t.start(Transfers.MAX,Transfers.sha(new byte[i]));
                assertThrows(IllegalStateException.class,()->t.start(Transfers.MAX,"a".repeat(64)));
            }
        }
    }
}
