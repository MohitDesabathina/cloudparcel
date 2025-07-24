package parcel;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.nio.file.*;
import java.time.Clock;
import java.io.IOException;
import jakarta.servlet.http.HttpServletRequest;

@SpringBootApplication
@EnableScheduling
public class Main {
    final Path root=Path.of(".runtime",System.getProperty("parcel.probe","live"));
    public static void main(String[] args)throws Exception{
        String probe=System.getProperty("parcel.probe","");
        if(!probe.isEmpty()&&!probe.matches("[0-9a-f]{32}"))throw new IllegalArgumentException();
        var context=SpringApplication.run(Main.class,"--spring.config.name=parcel",
            "--server.address=127.0.0.1","--server.port=0","--spring.main.banner-mode=off");
        int port=((org.springframework.boot.web.server.context.WebServerApplicationContext)context).getWebServer().getPort();
        System.out.println("CloudParcel http://127.0.0.1:"+port);
        if(!probe.isEmpty()){
            try(context){
                var stop=Path.of(".runtime",probe+"-"+Integer.getInteger("parcel.round",1)+".stop");
                for(int i=0;i<1200 && !Files.exists(stop);i++)Thread.sleep(100);
            }
        }
    }
    @Bean LocalCloud cloud()throws Exception{
        Files.createDirectories(root);
        return new LocalCloud(root.resolve("objects"));
    }
    @Bean Transfers transfers(LocalCloud cloud)throws Exception{
        return new Transfers(root.resolve("transfers"),cloud,Clock.systemUTC());
    }
}

@RestController
class Api {
    private final Transfers store;
    volatile boolean online=true;
    Api(Transfers store){this.store=store;}

    @GetMapping("/api")
    Map<String,Object> list(){
        synchronized(store){
            return Map.of("files",store.list(),"online",online,"quota",Transfers.QUOTA,"usage",store.usage());
        }
    }
    @GetMapping("/api/{id}/plan")
    Transfers.Plan plan(@PathVariable UUID id)throws IOException{return store.plan(id);}
    @PostMapping(value="/api/{id}/restart",headers="X-Parcel=local")
    Transfers.FileInfo restart(@PathVariable UUID id,@RequestHeader("X-Digest") String digest)throws IOException{
        return store.restart(id,digest);
    }
    private static byte[] read(HttpServletRequest request,int limit)throws IOException{
        if(request.getContentLengthLong()>limit)throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        var data=request.getInputStream().readNBytes(limit+1);
        if(data.length>limit)throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        return data;
    }
    @PostMapping(value="/api",headers="X-Parcel=local")
    Transfers.FileInfo start(HttpServletRequest request)throws IOException{
        var data=store.json.readValue(read(request,2048),Map.class);
        if(data==null||data.size()!=2||!(data.get("bytes") instanceof Integer size)
                ||!(data.get("digest") instanceof String digest))throw new IllegalArgumentException();
        return store.start(size,digest);
    }
    @PutMapping(value="/api/{id}/{part}",headers="X-Parcel=local")
    Transfers.FileInfo part(@PathVariable UUID id,@PathVariable int part,@RequestHeader("X-Digest") String digest,
                            HttpServletRequest request)throws Exception{
        return store.put(id,part,digest,read(request,Transfers.PART));
    }
    @PostMapping(value="/api/{id}/finish",headers="X-Parcel=local")
    Transfers.FileInfo finish(@PathVariable UUID id)throws Exception{return store.finish(id);}
    @PostMapping(value="/api/{id}/link",headers="X-Parcel=local")
    Map<String,String> link(@PathVariable UUID id){return Map.of("url",store.link(id,120));}
    @GetMapping("/fetch/{id}")
    ResponseEntity<byte[]> download(@PathVariable UUID id,@RequestParam long end,@RequestParam String sig){
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
            .cacheControl(CacheControl.noStore()).header("Content-Disposition","attachment; filename=parcel.txt")
            .body(store.fetch(id,end,sig));
    }
    @Scheduled(fixedDelay=1200)
    void scan(){
        try{store.scan();online=true;}
        catch(Exception e){online=false;}
    }
    @ExceptionHandler(SecurityException.class) @ResponseStatus(HttpStatus.FORBIDDEN) void forbidden(){}
    @ExceptionHandler({IllegalArgumentException.class,tools.jackson.core.JacksonException.class}) @ResponseStatus(HttpStatus.BAD_REQUEST) void invalid(){}
    @ExceptionHandler(IllegalStateException.class) @ResponseStatus(HttpStatus.CONFLICT) void conflict(){}
    @ExceptionHandler(IOException.class) @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE) void unavailable(){}
}
