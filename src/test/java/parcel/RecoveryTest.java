package parcel;

import java.io.IOException;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static parcel.Transfers.*;

class RecoveryTest {
    @TempDir Path root;
    Transfers open() throws IOException {return new Transfers(root,null,Clock.systemUTC());}

    @Test void repairOnlyDamagedPartsAndKeepEvidence()throws Exception{
        byte[] first=new byte[PART],tail={42},whole=Arrays.copyOf(first,PART+1);
        whole[PART]=42;
        UUID id;
        try(var t=open()){
            id=t.start(whole.length,sha(whole)).id();
            assertEquals("NEW",t.plan(id).parts().getFirst().status());
            t.put(id,0,sha(first),first);
            t.put(id,1,sha(tail),tail);
            Files.move(t.part(id,0),root.resolve("detached"));
            Files.write(t.part(id,1),new byte[]{9});
        }
        try(var t=open()){
            assertEquals(List.of("MISSING","CORRUPT"),t.plan(id).parts().stream().map(PartInfo::status).toList());
            assertThrows(IllegalStateException.class,()->t.finish(id));
            t.put(id,1,sha(tail),tail);
            assertEquals(1,t.plan(id).verifiedBytes());
            assertEquals(1,t.usage().archivedBytes());
            try(var copies=Files.newDirectoryStream(root,"*.bak")){
                assertArrayEquals(new byte[]{9},Files.readAllBytes(copies.iterator().next()));
            }
            t.put(id,0,sha(first),first);
            assertEquals("VERIFIED",t.plan(id).integrity());
            assertEquals(sha(whole),t.plan(id).wholeDigest());
            assertThrows(IllegalStateException.class,()->t.restart(id,sha(whole)));
        }
        try(var t=open()){
            assertEquals(1,t.usage().archivedBytes());
            assertEquals(QUOTA-whole.length,t.usage().remainingBytes());
            assertEquals(whole.length,t.usage().recordedBytes());
            assertEquals(whole.length,t.plan(id).verifiedBytes());
        }
    }

    @Test void mismatchedInputNeverDispatchesAndCanRestart()throws Exception{
        byte[] correct={1,2},wrong={3,4};
        UUID id;
        try(var t=open()){
            id=t.start(2,sha(correct)).id();
            t.put(id,0,sha(wrong),wrong);
            assertEquals("MISMATCH",t.plan(id).integrity());
            assertThrows(IllegalStateException.class,()->t.finish(id));
            assertThrows(IllegalStateException.class,()->t.restart(id,sha(wrong)));
            assertEquals("Uploading",t.find(id).state());
            assertTrue(t.restart(id,sha(correct)).parts().isEmpty());
            assertEquals(0,t.usage().recordedBytes());
            assertTrue(t.usage().archivedBytes()>wrong.length);
        }
        try(var t=open()){
            assertEquals("NEW",t.plan(id).parts().getFirst().status());
            t.put(id,0,sha(correct),correct);
            assertEquals("VERIFIED",t.plan(id).integrity());
            try(var backups=Files.newDirectoryStream(root,"*.part.*.bak")){
                assertArrayEquals(wrong,Files.readAllBytes(backups.iterator().next()));
            }
        }
    }
    @Test void rejectsOversizeMetadataAndChunkedBody()throws Exception{
        try(var t=open()){
            var api=new Api(t);
            var request=new MockHttpServletRequest(){
                @Override public long getContentLengthLong(){return -1;}
            };
            request.setContent(new byte[2049]);
            assertEquals(413,assertThrows(ResponseStatusException.class,()->api.start(request)).getStatusCode().value());
            request.setContent(new byte[PART+1]);
            assertEquals(413,assertThrows(ResponseStatusException.class,
                    ()->api.part(UUID.randomUUID(),0,"bad",request)).getStatusCode().value());
        }
        Files.write(root.resolve(UUID.randomUUID()+".json"),new byte[METADATA_LIMIT+1]);
        assertThrows(IOException.class,this::open);
    }

    @Test void resumeWithVerifiedPrefixAndRepairOnlyCorruptTail() throws Exception {
        byte[] prefix = new byte[PART];
        byte[] tail = {42};
        byte[] whole = Arrays.copyOf(prefix, PART + 1);
        whole[PART] = tail[0];
        UUID id;
        try (var t = open()) {
            id = t.start(whole.length, sha(whole)).id();
            t.put(id, 0, sha(prefix), prefix);
            t.put(id, 1, sha(tail), tail);
            Files.write(t.part(id, 1), new byte[]{9});
        }

        try (var t = open()) {
            var plan = t.plan(id);
            assertEquals(List.of("VERIFIED", "CORRUPT"),
                    plan.parts().stream().map(PartInfo::status).toList());
            assertEquals(PART, plan.verifiedBytes());
            assertEquals("INCOMPLETE", plan.integrity());

            t.put(id, 1, sha(tail), tail);
            assertEquals(tail.length, t.usage().archivedBytes());
        }

        try (var t = open()) {
            var repaired = t.plan(id);
            assertEquals("VERIFIED", repaired.integrity());
            assertEquals(whole.length, repaired.verifiedBytes());
            assertEquals(sha(whole), repaired.wholeDigest());
            assertEquals(tail.length, t.usage().archivedBytes());
        }
    }
}
