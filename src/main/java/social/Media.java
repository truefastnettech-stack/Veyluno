package social;

import com.cloudinary.Cloudinary;
import com.google.cloud.firestore.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.net.http.HttpRequest;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.time.Duration;
import static social.Server.require;
import static java.util.Map.of;

@RestController
class Media {
 final Server s;
 Media(Server s){this.s=s;}
 static Cloudinary cloud(){return new Cloudinary(System.getenv("CLOUDINARY_URL"));}
 static final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
 static void run(String... args)throws Exception{
  var process=new ProcessBuilder(args).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
  if(!process.waitFor(40,TimeUnit.SECONDS)){process.destroyForcibly();throw new IOException("Transcode timeout");}
  require(process.exitValue()==0);
 }
 static void screen(Path file)throws Exception{
  String url=System.getenv("IMAGE_REVIEW_URL");
  require(url!=null&&url.startsWith("https://"));
  var request=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).header("Content-Type","image/jpeg")
    .header("Authorization","Bearer "+Objects.requireNonNull(System.getenv("IMAGE_REVIEW_TOKEN"))).POST(HttpRequest.BodyPublishers.ofFile(file)).build();
  var result=http.send(request,HttpResponse.BodyHandlers.ofString());
  require(result.statusCode()==200&&"allow".equals(result.body().strip()));
 }
 @PostMapping(value="/uploads/{kind}",consumes="application/octet-stream")
 public Object upload(@RequestHeader("Authorization") String header,@PathVariable("kind") String kind,InputStream stream)throws Exception{
  String uid=s.token(header).getUid();
  require(s.exists("users",uid)&&Set.of("image","video","proof").contains(kind));
  boolean video=kind.equals("video");
  byte[] raw=stream.readNBytes((video?25000000:8000000)+1);
  require(raw.length>12&&raw.length<=(video?25000000:8000000));
  String headerBytes=new String(raw,0,12,java.nio.charset.StandardCharsets.ISO_8859_1);
  require(video?headerBytes.substring(4,8).equals("ftyp"):headerBytes.startsWith("ÿØÿ")||headerBytes.startsWith("\u0089PNG")||headerBytes.endsWith("WEBP"));
  var temp=Files.createTempDirectory("hm");
  try{
   var input=temp.resolve("original");Files.write(input,raw);
   var clean=temp.resolve(video?"out.mp4":"out.jpg");
   List<String> command=new ArrayList<>(List.of("ffmpeg","-nostdin","-protocol_whitelist","file","-threads","2","-i",input.toString(),"-map_metadata","-1","-map_chapters","-1","-map","0:v:0","-vf","scale=1440:1440:force_original_aspect_ratio=decrease:force_divisible_by=2"));
   if(video)command.addAll(List.of("-map","0:a:0?","-t","10","-c:v","libx264","-threads","2","-pix_fmt","yuv420p","-c:a","aac","-movflags","+faststart"));
   else command.addAll(List.of("-frames:v","1","-q:v","3"));
   command.add(clean.toString());run(command.toArray(String[]::new));require(Files.size(clean)>0);
   if(video){
    var probe=new ProcessBuilder("ffprobe","-v","error","-show_entries","format=duration","-of","csv=p=0",clean.toString()).start();
    require(probe.waitFor(5,TimeUnit.SECONDS)&&probe.exitValue()==0);
    double seconds=Double.parseDouble(new String(probe.getInputStream().readAllBytes()).strip());
    require(seconds>0&&seconds<=10.05);
    for(String fraction:List.of("0.1","0.5","0.9")){
     var frame=temp.resolve(fraction+".jpg");
     run("ffmpeg","-nostdin","-ss",String.valueOf(seconds*Double.parseDouble(fraction)),"-i",clean.toString(),"-frames:v","1",frame.toString());
     screen(frame);
    }
   }else if(!kind.equals("proof"))screen(clean);
   String key=UUID.randomUUID().toString(),type=video?"video":"image";
   var result=cloud().uploader().upload(clean.toFile(),of("resource_type",type,"type","authenticated","public_id","shortpost/"+key,"overwrite",false));
   require(!video||result.get("duration") instanceof Number duration&&duration.doubleValue()<=10.05);
   s.ref("assets",key).create(of("owner",uid,"kind",kind,"time",System.currentTimeMillis())).get();
   if(kind.equals("proof"))s.ref("assets",key).update("purgeAt",System.currentTimeMillis()+86400000).get();
   return of("id",key);
  }finally{
   try(var paths=Files.list(temp)){for(var path:paths.toList())Files.deleteIfExists(path);}
   Files.deleteIfExists(temp);
  }
 }
 static ResponseEntity<byte[]> serve(String key,boolean video)throws Exception{
  require(key.matches("[a-f0-9-]{36}"));
  String url=cloud().url().secure(true).signed(true).type("authenticated").resourceType(video?"video":"image").generate("shortpost/"+key+(video?".mp4":".jpg"));
  var response=http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
  require(response.statusCode()==200);
  return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(video?MediaType.valueOf("video/mp4"):MediaType.IMAGE_JPEG).body(response.body());
 }
 @GetMapping("/media/{post}/{key}")
 public ResponseEntity<byte[]> media(@RequestHeader(value="Authorization",required=false) String h,@PathVariable("post") String id,@PathVariable("key") String key)throws Exception{
  var p=s.post(id,h==null?"":s.token(h).getUid());
  require(p.get("assets") instanceof List<?> assets&&assets.contains(key));
  return serve(key,Boolean.TRUE.equals(p.getBoolean("video")));
 }
}
