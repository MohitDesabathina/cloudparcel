package parcel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import static org.junit.jupiter.api.Assertions.*;
import static parcel.Transfers.*;

class MultipartRetryTest {
    @Test void retryAfterLosingFirstPartReceipt() throws Exception {
        Path root = Files.createTempDirectory(Path.of("target"), "retry-");
        Path stage = root.resolve("stage");
        byte[] bytes = new byte[PART + 3];
        Arrays.fill(bytes, (byte) 'a');
        bytes[PART] = 'b';
        byte[] first = Arrays.copyOf(bytes, PART);
        byte[] tail = Arrays.copyOfRange(bytes, PART, bytes.length);
        try (var cloud = new LocalCloud(root.resolve("objects"))) {
            S3Client actual = cloud.s3;
            List<String> calls = new ArrayList<>();
            var lost = new UncheckedIOException(new IOException("Lost part receipt"));
            var dropNext = new AtomicBoolean(true);
            // Delegate to S3Mock first. Drop one successful response at the SDK boundary.
            cloud.s3 = (S3Client) Proxy.newProxyInstance(S3Client.class.getClassLoader(),
                new Class<?>[]{S3Client.class}, (proxy, method, args) -> {
                    Object response;
                    try {
                        response = method.invoke(actual, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                    calls.add(method.getName());
                    if (method.getName().equals("uploadPart") && dropNext.getAndSet(false)) throw lost;
                    return response;
                });
            UUID id;
            try (var t = new Transfers(stage, cloud, Clock.systemUTC())) {
                id = t.start(bytes.length, sha(bytes)).id();
                t.put(id, 0, sha(first), first);
                t.put(id, 1, sha(tail), tail);
                assertSame(lost, assertThrows(UncheckedIOException.class, () -> t.finish(id)));
                assertEquals(List.of("createMultipartUpload", "uploadPart", "abortMultipartUpload"), calls);
                assertEquals("Uploading", t.find(id).state());
                assertEquals("VERIFIED", t.plan(id).integrity());
            }
            calls.clear();
            // Reopen the staged data without resending either local part.
            try (var t = new Transfers(stage, cloud, Clock.systemUTC())) {
                assertEquals("Queued", t.finish(id).state());
                assertEquals(List.of("createMultipartUpload", "uploadPart", "uploadPart",
                    "completeMultipartUpload"), calls);
                t.scan();
                assertEquals("Clean", t.find(id).state());
                assertArrayEquals(bytes, cloud.get(id.toString()));
            }
        }
    }
}
