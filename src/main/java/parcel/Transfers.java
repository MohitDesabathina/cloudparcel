package parcel;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.channels.*;
import java.security.*;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.json.JsonMapper;

/** A single local writer publishes state after each durable part. */
final class Transfers implements AutoCloseable {
    static final int PART=5*1024*1024, MAX=64*1024*1024;
    static final long QUOTA=256L*1024*1024;
    static final int MAX_FILES=256, METADATA_LIMIT=8192, MAX_BACKUPS=4096;
    record Usage(long reservedBytes,long remainingBytes,long recordedBytes,int files,int maxFiles,
                 int partBytes,int maxBytes,long archivedBytes){}
    record PartInfo(int index,int bytes,String digest,String status){}
    record Plan(UUID id,String state,int bytes,String digest,int verifiedBytes,String wholeDigest,
                String integrity,List<PartInfo> parts){}
    long archivedBytes;
    int backups;
    record FileInfo(UUID id,int bytes,String digest,List<String> parts,String state,int lines){
        int count(){return (bytes+PART-1)/PART;}
        FileInfo state(String status,int total){return new FileInfo(id,bytes,digest,parts,status,total);}
    }
    final Path dir;
    final Map<UUID,FileInfo> files=new LinkedHashMap<>();
    final JsonMapper json=JsonMapper.builder().build();
    final FileChannel owner;
    final LocalCloud cloud;
    final byte[] secret=new byte[32];
    final Clock clock;
    Transfers(Path dir,LocalCloud cloud,Clock clock)throws IOException{
        this.dir=Files.createDirectories(dir);
        this.cloud=cloud;
        this.clock=clock;
        owner=FileChannel.open(dir.resolve("writer.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
        try{
            if(owner.tryLock()==null)throw new IOException("Already running");
            new SecureRandom().nextBytes(secret);
            try(var backupsOnDisk=Files.newDirectoryStream(dir,"*.bak")){
                for(var p:backupsOnDisk){
                    if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||++backups>MAX_BACKUPS)
                        throw new IOException("Invalid recovery archive");
                    archivedBytes=Math.addExact(archivedBytes,Files.size(p));
                }
            }
            long reserved=0;
            try(var entries=Files.newDirectoryStream(dir,"*.json")){
                for(Path p:entries){
                    if(files.size()>=MAX_FILES||!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))
                        throw new IOException("Invalid metadata file");
                    FileInfo f;
                    try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){
                        byte[] raw=in.readNBytes(METADATA_LIMIT+1);
                        if(raw.length>METADATA_LIMIT)throw new IOException("Metadata too large");
                        f=json.readValue(raw,FileInfo.class);
                    }catch(tools.jackson.core.JacksonException bad){throw new IOException("Invalid metadata",bad);}
                    if(f==null||f.id==null||!p.getFileName().toString().equals(f.id+".json")||f.bytes<1||f.bytes>MAX||
                       (reserved+=f.bytes)>QUOTA||f.digest==null||!f.digest.matches("[a-f0-9]{64}")||
                       f.parts==null||f.parts.size()>f.count()||f.parts.stream().anyMatch(d->d==null||!d.matches("[a-f0-9]{64}"))||
                       f.state==null||!Set.of("Uploading","Queued","Clean","Rejected").contains(f.state)||
                       (!f.state.equals("Uploading")&&f.parts.size()!=f.count())||f.lines<0||f.lines>f.bytes||
                       (!f.state.equals("Clean")&&f.lines!=0))
                        throw new IOException("Invalid metadata");
                    files.put(f.id,new FileInfo(f.id,f.bytes,f.digest,List.copyOf(f.parts),f.state,f.lines));
                    if(f.state.equals("Queued"))cloud.dispatch(f.id.toString());
                }
            }
        }catch(Throwable t){owner.close();throw t;}
    }
    static String sha(byte[] data){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));}
        catch(GeneralSecurityException e){throw new IllegalStateException(e);}
    }
    private void publish(Path dest,byte[] data)throws IOException{
        var tmp=Files.createTempFile(dir,"pending",".tmp");
        try(var stream=new FileOutputStream(tmp.toFile())){
            stream.write(data);stream.getFD().sync();
        }
        Files.move(tmp,dest,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    private FileInfo save(FileInfo f)throws IOException{
        publish(dir.resolve(f.id+".json"),json.writeValueAsBytes(f));
        files.put(f.id,f);
        return f;
    }
    synchronized List<FileInfo> list(){return List.copyOf(files.values());}
    synchronized FileInfo start(int bytes,String digest)throws IOException{
        if(bytes<1||bytes>MAX||digest==null||!digest.matches("[a-f0-9]{64}"))throw new IllegalArgumentException();
        for(var f:files.values())if(f.bytes==bytes&&digest.equals(f.digest))return f;
        if(files.size()>=MAX_FILES||bytes+files.values().stream().mapToLong(FileInfo::bytes).sum()>QUOTA)
            throw new IllegalStateException("Quota");
        return save(new FileInfo(UUID.randomUUID(),bytes,digest,List.of(),"Uploading",0));
    }
    FileInfo find(UUID id){var f=files.get(id);if(f==null)throw new IllegalArgumentException();return f;}
    Path part(UUID id,int index){return dir.resolve(id+"-"+index+".part");}
    synchronized Usage usage(){
        long reserved=0,recorded=0;
        for(var f:files.values()){
            reserved+=f.bytes;
            recorded+=Math.min(f.bytes,f.parts.size()*PART);
        }
        return new Usage(reserved,QUOTA-reserved,recorded,files.size(),MAX_FILES,PART,MAX,archivedBytes);
    }
    private static byte[] readPart(Path path,int expected)throws IOException{
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.size(path)!=expected)return null;
        try(var in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)){
            var bytes=in.readNBytes(expected+1);
            return bytes.length==expected?bytes:null;
        }
    }
    synchronized Plan plan(UUID id)throws IOException{
        var f=find(id);
        MessageDigest whole;
        try{whole=MessageDigest.getInstance("SHA-256");}
        catch(GeneralSecurityException e){throw new IllegalStateException(e);}
        List<PartInfo> parts=new ArrayList<>();
        int verified=0;
        for(int i=0;i<f.count();i++){
            int length=Math.min(PART,f.bytes-i*PART);
            String digest=i<f.parts.size()?f.parts.get(i):null;
            String status="NEW";
            if(digest!=null){
                Path path=part(id,i);
                status="MISSING";
                if(!Files.notExists(path,LinkOption.NOFOLLOW_LINKS)){
                    byte[] data=readPart(path,length);
                    status="CORRUPT";
                    if(data!=null&&digest.equals(sha(data))){
                        status="VERIFIED";
                        whole.update(data);
                        verified+=length;
                    }
                }
            }
            parts.add(new PartInfo(i,length,digest,status));
        }
        String actual=verified==f.bytes?HexFormat.of().formatHex(whole.digest()):null;
        return new Plan(id,f.state,f.bytes,f.digest,verified,actual,
                actual==null?"INCOMPLETE":actual.equals(f.digest)?"VERIFIED":"MISMATCH",List.copyOf(parts));
    }
    private long backupSize(Path p)throws IOException{
        if(Files.notExists(p,LinkOption.NOFOLLOW_LINKS))return 0;
        if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))throw new IOException("Invalid part file");
        long size=Files.size(p);
        if(size>QUOTA)throw new IllegalStateException("Recovery archive full");
        return size;
    }
    private void checkCapacity(long bytes,int count){
        if(archivedBytes+bytes>QUOTA||backups+count>MAX_BACKUPS)
            throw new IllegalStateException("Recovery archive full");
    }
    private void archive(Path p)throws IOException{
        if(Files.notExists(p,LinkOption.NOFOLLOW_LINKS))return;
        long size=backupSize(p);
        checkCapacity(size,1);
        Files.move(p,p.resolveSibling(p.getFileName()+"."+UUID.randomUUID()+".bak"),StandardCopyOption.ATOMIC_MOVE);
        archivedBytes+=size;
        backups++;
    }
    synchronized FileInfo restart(UUID id,String digest)throws IOException{
        var f=find(id);
        if(!f.state.equals("Uploading")||!f.digest.equals(digest))throw new IllegalStateException();
        if(f.parts.isEmpty())return f;
        if(plan(id).integrity.equals("VERIFIED"))throw new IllegalStateException("Already complete");
        long size=0;
        for(int i=0;i<f.parts.size();i++)size+=backupSize(part(id,i));
        byte[] manifest=json.writeValueAsBytes(f);
        checkCapacity(size+manifest.length,f.parts.size()+1);
        publish(dir.resolve(id+"."+UUID.randomUUID()+".manifest.bak"),manifest);
        archivedBytes+=manifest.length;
        backups++;
        // Reset first. On interruption put() will archive any still-present unrecorded bytes.
        var reset=save(new FileInfo(id,f.bytes,f.digest,List.of(),"Uploading",0));
        for(int i=0;i<f.parts.size();i++)archive(part(id,i));
        return reset;
    }
    synchronized FileInfo put(UUID id,int n,String digest,byte[] data)throws IOException{
        var f=find(id);
        if(n<0||n>=f.count()||n>f.parts.size()||data.length!=Math.min(PART,f.bytes-n*PART)
            || !sha(data).equals(digest))throw new IllegalArgumentException();
        if(n<f.parts.size()){
            if(!f.parts.get(n).equals(digest))throw new IllegalStateException("Part conflict");
            if(f.state.equals("Uploading")){
                byte[] original=readPart(part(id,n),data.length);
                if(original==null||!sha(original).equals(digest)){
                    archive(part(id,n));
                    publish(part(id,n),data);
                }
            }
            return f;
        }
        if(!f.state.equals("Uploading"))throw new IllegalStateException();
        archive(part(id,n));
        publish(part(id,n),data);
        var hashes=new ArrayList<>(f.parts);hashes.add(digest);
        return save(new FileInfo(id,f.bytes,f.digest,List.copyOf(hashes),f.state,0));
    }
    synchronized FileInfo finish(UUID id)throws IOException{
        var f=find(id);
        if(f.state.equals("Queued")){cloud.dispatch(id.toString());return f;}
        if(!f.state.equals("Uploading"))return f;
        var checked=plan(id);
        if(!checked.integrity.equals("VERIFIED"))throw new IllegalStateException(checked.integrity);
        List<Path> paths=new ArrayList<>();
        for(int i=0;i<f.count();i++)paths.add(part(id,i));
        cloud.upload(id.toString(),paths);
        f=save(f.state("Queued",0));
        cloud.dispatch(id.toString());
        return f;
    }
    synchronized void scan()throws IOException{
        for(var msg:cloud.sqs.receiveMessage(b->b.queueUrl(cloud.url).maxNumberOfMessages(5)).messages()){
            UUID id;
            try{id=UUID.fromString(msg.body());}catch(IllegalArgumentException bad){id=null;}
            var f=files.get(id);
            if(f!=null&&f.state.equals("Queued")){
                byte[] bytes=cloud.get(id.toString());
                boolean valid=bytes.length==f.bytes&&sha(bytes).equals(f.digest);
                int lines=0;
                for(byte x:bytes){
                    if(x==10)lines++;
                    else if(x!=13&&x!=9&&(x<32||x>126))valid=false;
                }
                if(bytes.length>0&&bytes[bytes.length-1]!=10)lines++;
                if(new String(bytes,StandardCharsets.US_ASCII).contains("BLOCK_TEST"))valid=false;
                save(f.state(valid?"Clean":"Rejected",valid?lines:0));
            }
            cloud.sqs.deleteMessage(b->b.queueUrl(cloud.url).receiptHandle(msg.receiptHandle()));
        }
    }
    private String signature(UUID id,long expiry){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((id+"|"+expiry).getBytes(StandardCharsets.US_ASCII)));
        }catch(GeneralSecurityException e){throw new IllegalStateException(e);}
    }
    synchronized String link(UUID id,int seconds){
        if(!find(id).state.equals("Clean")||seconds<1||seconds>900)throw new IllegalArgumentException();
        long end=clock.instant().getEpochSecond()+seconds;
        return "/fetch/"+id+"?end="+end+"&sig="+signature(id,end);
    }
    synchronized byte[] fetch(UUID id,long end,String sig){
        if(end<=clock.instant().getEpochSecond()||!MessageDigest.isEqual(signature(id,end).getBytes(StandardCharsets.US_ASCII),
             sig.getBytes(StandardCharsets.US_ASCII)))throw new SecurityException();
        var f=find(id);
        if(!f.state.equals("Clean"))throw new SecurityException();
        var data=cloud.get(id.toString());
        if(!sha(data).equals(f.digest))throw new SecurityException();
        return data;
    }
    public void close()throws IOException{owner.close();}
}
