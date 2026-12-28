package social;

import com.google.firebase.auth.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.security.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Map.of;
import static social.Server.require;
import org.springframework.web.bind.annotation.*;

@RestController
class EmailCode {
 final Server server;
 final SecureRandom random=new SecureRandom();
 final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
 EmailCode(Server server){this.server=server;}
 static String digest(String key,String uid,String address,String code)throws Exception{
  Mac mac=Mac.getInstance("HmacSHA256");
  mac.init(new SecretKeySpec(key.getBytes(UTF_8),"HmacSHA256"));
  return Base64.getEncoder().encodeToString(mac.doFinal((uid+"\n"+address+"\n"+code).getBytes(UTF_8)));
 }
 boolean redeem(String uid,String hash,long now)throws Exception{
  var ref=server.ref("emailChallenges",uid);
  return server.db.runTransaction(tx->{
   var doc=tx.get(ref).get();
   if(!doc.exists()||doc.getLong("expires")<=now||doc.getLong("tries")>=5)return false;
   if(MessageDigest.isEqual(hash.getBytes(UTF_8),doc.getString("hash").getBytes(UTF_8))){
    tx.update(ref,"tries",5,"hash","");return true;
   }
   tx.update(ref,"tries",doc.getLong("tries")+1);return false;
  }).get();
 }
 @PostMapping("/api/emailCode")
 public Object code(@RequestHeader("Authorization")String header,@RequestBody Map<String,String> input)throws Exception{
  require(header.startsWith("Bearer "));
  var auth=FirebaseAuth.getInstance();
  var token=auth.verifyIdToken(header.substring(7),true);
  String uid=token.getUid(),email=token.getEmail(),value=input.getOrDefault("value","");
  require(email!=null&&!token.isEmailVerified()&&email.equals(auth.getUser(uid).getEmail()));
  String secret=System.getenv("EMAIL_CODE_SECRET");
  require(secret!=null&&secret.length()>=32);
  long now=System.currentTimeMillis();
  if("check".equals(input.get("id"))){
   require(value.matches("[0-9]{6}"));
   if(!redeem(uid,digest(secret,uid,email,value),now))return of("ok",false);
   require(email.equals(auth.getUser(uid).getEmail()));
   auth.updateUser(new UserRecord.UpdateRequest(uid).setEmailVerified(true));
   return of("ok",true);
  }
  require("send".equals(input.get("id")));
  String key=System.getenv("RESEND_API_KEY"),from=System.getenv("MAIL_FROM");
  require(key!=null&&from!=null);
  String pin=String.format(Locale.ROOT,"%06d",random.nextInt(1000000));
  String hash=digest(secret,uid,email,pin);
  var ref=server.ref("emailChallenges",uid);
  boolean sent=server.db.runTransaction(tx->{
   var old=tx.get(ref).get();
   long start=old.exists()?old.getLong("start"):now;
   boolean reset=now-start>=3600000;
   long count=old.exists()&&!reset?old.getLong("count"):0;
   if(count>=5||old.exists()&&now-old.getLong("sent")<60000)return false;
   tx.set(ref,of("start",reset?now:start,"count",count+1,"sent",now,"expires",now+600000,"tries",0,"hash",hash));return true;
  }).get();
  if(!sent)return of("wait",true);
  String json=new ObjectMapper().writeValueAsString(of("from",from,"to",List.of(email),"subject","Verify your Veyluno email","text","Your Veyluno code is "+pin+". It expires in 10 minutes. Never share it."));
  var req=HttpRequest.newBuilder(URI.create("https://api.resend.com/emails")).timeout(Duration.ofSeconds(15))
    .header("Authorization","Bearer "+key).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
  require(client.send(req,HttpResponse.BodyHandlers.discarding()).statusCode()/100==2);
  return of("ok",true);
 }
}
