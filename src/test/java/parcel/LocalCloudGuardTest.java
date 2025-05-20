package parcel;

import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LocalCloudGuardTest {
    @Test void sdkTargetsStayPinned(){
        LocalCloud.checkEndpoint(LocalCloud.endpoint(1234).resolve("/scan"),1234);
        assertThrows(IllegalArgumentException.class,()->LocalCloud.endpoint(0));
        for(String url:List.of("http://127.0.0.1:1235","http://example.invalid:1234",
                "http://localhost:1234","http://name@127.0.0.1:1234","https://127.0.0.1:1234"))
            assertThrows(SecurityException.class,()->LocalCloud.checkEndpoint(URI.create(url),1234));
        LocalCloud.validateKey(UUID.randomUUID().toString());
        for(String key:List.of("../test","abc/test","","a?query","a".repeat(129)))
            assertThrows(IllegalArgumentException.class,()->LocalCloud.validateKey(key));
    }

    @Test void strictDownloadLength()throws IOException {
        byte[] raw={1,2,3};
        assertArrayEquals(raw,LocalCloud.readObject(new ByteArrayInputStream(raw),3L));
        for(long length:new long[]{0,2,4,Transfers.MAX+1L,Long.MAX_VALUE})
            assertThrows(IOException.class,()->LocalCloud.readObject(new ByteArrayInputStream(raw),length));
        assertThrows(IOException.class,()->LocalCloud.readObject(new ByteArrayInputStream(raw),null));
    }

    @Test void sizesCheckedBeforeStartingMultipart()throws IOException {
        var root=Files.createTempDirectory(Path.of("target"),"parts");
        var chunk=Files.write(root.resolve("chunk"),new byte[Transfers.PART]);
        var tail=Files.writeString(root.resolve("tail"),"ok");
        assertEquals(List.of((long)Transfers.PART,2L),LocalCloud.sizes(List.of(chunk,tail)));
        assertThrows(IllegalArgumentException.class,()->LocalCloud.sizes(List.of()));
        assertThrows(IllegalArgumentException.class,()->LocalCloud.sizes(List.of(tail,chunk)));
        assertThrows(IllegalArgumentException.class,()->LocalCloud.sizes(Collections.nCopies(13,chunk)));
        assertThrows(IllegalArgumentException.class,()->LocalCloud.sizes(List.of(root)));
    }
}
