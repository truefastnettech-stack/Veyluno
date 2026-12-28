package social;
import com.google.cloud.firestore.*;
import com.google.firebase.auth.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.*;
import static social.Server.require;
import static java.util.Map.of;

@RestController
@EnableScheduling
class Verification {
 final Server s;
 static final long MONTH=2592000000L;
 Verification(Server s){this.s=s;}
 @PostMapping("/api/verification")
 public Object apply(@RequestHeader("Authorization") String h,@RequestBody Map<String,String> data)throws Exception{
  var user=s.token(h);String uid=user.getUid();
  var req=s.ref("verification",uid);long now=System.currentTimeMillis();
  String badge=data.getOrDefault("id","");
  if(badge.isEmpty()){
   var r=req.get().get();
   return r.exists()?of("state",r.getString("status"),"reason",r.getData().getOrDefault("reason","")):of("state","Not submitted");
  }
  require(Set.of("blue","green").contains(badge));
  String domain=data.getOrDefault("domain","").strip().toLowerCase(Locale.ROOT);
  if(badge.equals("green"))require(domain.matches("[a-z0-9.-]+[.][a-z]{2,}")&&user.getEmail().toLowerCase(Locale.ROOT).endsWith("@"+domain));
  String[] keys=data.get("value").split(",");
  require(keys.length==(badge.equals("blue")?2:1)&&new HashSet<>(List.of(keys)).size()==keys.length);
  s.db.runTransaction(tx->{
   var profile=tx.get(s.ref("users",uid)).get();var old=tx.get(req).get();
   var penalties=tx.get(s.ref("penalties",uid)).get();
   require(profile.exists()&&!profile.getString("bio").isBlank()&&(!penalties.exists()||penalties.getLong("count")==0));
   require(!old.exists()||old.getLong("decisionTime")!=null&&now-old.getLong("decisionTime")>=MONTH);
   for(String key:keys){
    var r=tx.get(s.ref("assets",key)).get();
    require(uid.equals(r.getString("owner"))&&"proof".equals(r.getString("kind"))&&r.getLong("time")>now-3600000&&!r.contains("submitted"));
   }
   for(String key:keys)tx.update(s.ref("assets",key),"submitted",true,"purgeAt",FieldValue.delete());
   tx.set(req,of("status","pending","requested",badge,"name",profile.getString("name"),"handle",profile.getString("handle"),"proof",List.of(keys),"time",now,"domain",domain));
   return true;
  }).get();
  return of("state","pending");
 }
 @GetMapping("/admin/proof/{id}/{index}")
 public ResponseEntity<byte[]> proof(@RequestHeader("Authorization") String h,@PathVariable("id") String id,@PathVariable("index") int index)throws Exception{
  String uid=s.staffUid(h);String role=s.ref("staff",uid).get().get().getString("role");
  require(!uid.equals(id)&&("admin".equals(role)||"super".equals(role)));
  var req=s.ref("verification",id).get().get();require("pending".equals(req.getString("status")));
  s.c("audit").add(of("actor",uid,"action","reviewProof","id",id,"time",System.currentTimeMillis())).get();
  return Media.serve((String)((List<?>)req.get("proof")).get(index),false);
 }
 @Scheduled(fixedDelay=3600000L)
 void cleanup()throws Exception{
  long now=System.currentTimeMillis();
  for(var r:s.c("assets").whereLessThanOrEqualTo("purgeAt",now).limit(60).get().get()){
   if(!"proof".equals(r.getString("kind")))continue;
   var result=Media.cloud().uploader().destroy("shortpost/"+r.getId(),of("type","authenticated","resource_type","image","invalidate",true));
   if(Set.of("ok","not found").contains(result.get("result")))r.getReference().delete().get();
  }
 }
}
