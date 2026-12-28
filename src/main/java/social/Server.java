package social;
import com.google.cloud.firestore.*;
import com.google.firebase.*;
import com.google.firebase.auth.*;
import com.google.firebase.cloud.FirestoreClient;
import java.util.*;
import java.util.stream.*;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import static java.util.Map.of;

@SpringBootApplication
@RestController
public class Server extends Features {
 public static void main(String[] args)throws Exception{
  boolean demo="demo-social-test".equals(System.getenv("FIREBASE_PROJECT"))&&"127.0.0.1:8097".equals(System.getenv("FIRESTORE_EMULATOR_HOST"));
  var credentials=demo?com.google.auth.oauth2.GoogleCredentials.create(new com.google.auth.oauth2.AccessToken("owner",new Date(System.currentTimeMillis()+600000))):com.google.auth.oauth2.GoogleCredentials.getApplicationDefault();
  FirebaseApp.initializeApp(FirebaseOptions.builder().setCredentials(credentials).setProjectId(System.getenv("FIREBASE_PROJECT")).build());
  SpringApplication.run(Server.class,args);
 }

 CollectionReference c(String type){return db.collection("shortpost").document("v1").collection(type);}
 DocumentReference ref(String type,String key){
  require(key!=null&&key.matches("[A-Za-z0-9_-]{1,160}"));return c(type).document(key);
 }
 boolean exists(String type,String key)throws Exception{return c(type).document(key).get().get().exists();}
 static void require(boolean ok){if(!ok)throw new ResponseStatusException(HttpStatus.FORBIDDEN);}
 FirebaseToken token(String header)throws Exception{
  require(header!=null&&header.startsWith("Bearer "));
  var t=FirebaseAuth.getInstance().verifyIdToken(header.substring(7),true);
  require(t.isEmailVerified());
  var ban=ref("suspended",t.getUid()).get().get();
  require(!ban.exists()||ban.getLong("until")!=null&&ban.getLong("until")<=System.currentTimeMillis());return t;
 }
 List<QueryDocumentSnapshot> list(Query q)throws Exception{return q.limit(80).get().get().getDocuments();}
 Set<String> targets(String type,String uid)throws Exception{
  if(uid.isEmpty())return Set.of();
  return c(type).whereEqualTo("actor",uid).get().get().getDocuments().stream().map(d->d.getString("target")).collect(Collectors.toSet());
 }
 boolean suspended(String uid)throws Exception{
  var ban=ref("suspended",uid).get().get();
  return ban.exists()&&(ban.getLong("until")==null||ban.getLong("until")>System.currentTimeMillis());
 }
 boolean blocked(String a,String b)throws Exception{return !a.isEmpty()&&(exists("block",a+"~"+b)||exists("block",b+"~"+a));}
 DocumentSnapshot post(String id,String uid)throws Exception{
  var p=ref("posts",id).get().get();require("live".equals(p.getString("status")));
  String author=p.getString("author");require(allowed(uid,author)&&!blocked(uid,author)&&!suspended(author));return p;
 }
 Map<String,Object> person(DocumentSnapshot u){return of("badge",u.getData().getOrDefault("badge",""),"link",u.getData().getOrDefault("link",""),"person",true,"author",u.getId(),"name",u.getString("name")+"  @"+u.getString("handle"),"text",u.getString("bio"));}
 @PostMapping("/api/{op}")
 public Object api(@PathVariable("op") String op,@RequestHeader(value="Authorization",required=false) String h,@RequestBody Map<String,String> data)throws Exception{
  String id=data.getOrDefault("id",""),v=data.getOrDefault("value","").strip();
  require(id.length()<=160&&v.length()<=500);
  String me=h==null?"":token(h).getUid();
  require(!me.isEmpty()||Set.of("feed","user","thread","search","config").contains(op));
  return dispatch(op,me,id,v,data);
 }
 Object dispatch(String op,String me,String id,String v,Map<String,String> data)throws Exception{
  long now=System.currentTimeMillis();
  if(op.equals("config")){
   var cfg=ref("config","app").get().get();return cfg.exists()?cfg.getData():of();
  }
  var cfg=ref("config","app").get().get();
  if(cfg.exists())require(!Boolean.TRUE.equals(cfg.getBoolean("maintenance"))&&(cfg.getLong("min")==null||Long.parseLong(data.getOrDefault("version","0"))>=cfg.getLong("min")));
  if(op.equals("available"))return of("available",valid(id)&&!exists("handles",id));

  if(op.equals("save")){
   String handle=id.toLowerCase(Locale.ROOT);String[] info=v.split("\n",2);
   require(handle.matches("[a-z][a-z0-9_]{2,23}")&&!Set.of("admin","support","veyluno","heymivo","moderator").contains(handle)&&!info[0].isBlank()&&info[0].length()<=60);
   var user=ref("users",me);var reserved=ref("handles",handle);
   db.runTransaction(tx->{
    var old=tx.get(user).get();var taken=tx.get(reserved).get();
    require(!taken.exists()||me.equals(taken.getString("uid")));
    if(old.exists()&&!handle.equals(old.getString("handle")))tx.delete(ref("handles",old.getString("handle")));
    tx.set(reserved,of("uid",me));String link=data.getOrDefault("link","").strip();
    require(link.isEmpty()||link.matches("https://[^\\s]{1,180}"));
    boolean same=old.exists()&&handle.equals(old.getString("handle"))&&info[0].equals(old.getString("name"));
    if(old.exists()&&!same&&Set.of("blue","green").contains(old.getData().getOrDefault("badge","")))tx.set(ref("verification",me),of("status","revoked","decisionTime",0L,"reason","Profile changed"),SetOptions.merge());
    tx.set(user,of("handle",handle,"name",info[0],"bio",info.length>1?info[1]:"","link",link,"badge",same?old.getData().getOrDefault("badge",""):""),SetOptions.merge());return true;
   }).get();return of();
  }
  var self=me.isEmpty()?null:ref("users",me).get().get();
  if(self!=null&&!self.exists())return of("setup",true);
  if(op.equals("topics")){
   require(v.isEmpty()||v.matches("[a-z]{2,18}(,[a-z]{2,18}){0,7}"));
   ref("interests",me).set(of("topics",v)).get();return of();
  }
  String name=self==null?"":self.getString("name");
  List<Object> rows=new ArrayList<>();
  if(Set.of("post","reply","series","poll","change").contains(op)){
   for(var rule:list(c("filters")))require(!v.toLowerCase(Locale.ROOT).contains(rule.getString("word")));
   var penalty=ref("penalties",me).get().get();
   require(!penalty.exists()||penalty.getLong("until")<=now);
  }
  Object extra=extra(op,me,id,v,name,data);
  if(extra!=null)return extra;
  switch(op){
   case "post","reply","series","poll" -> {
    return publish(op,me,id,v,name,data);
   }
   case "delete","change" -> {
    var p=post(id,me);require(me.equals(p.getString("author")));
    if(op.equals("delete"))p.getReference().update("status","deleted").get();
    else{
     require(!v.isBlank()&&now-p.getLong("time")<1800000);
     db.batch().set(p.getReference().collection("history").document(),of("text",p.getString("text"),"time",now)).update(p.getReference(),"text",v).commit().get();
    }
   }
   case "report" -> {
    require(!v.isBlank());var p=post(id,me);
    var report=c("reports").document();
    var urgent="urgent".equals(data.get("severity"));
    report.create(of("reporter",me,"target",id,"reason",v,"author",p.getString("author"),"context",p.getString("text"),"time",now,"status","open","severity",urgent?2:1,"due",now+(urgent?7200000:86400000))).get();
    return of("reference",report.getId());
   }
   case "like","bookmark","repost","mute","block","follow" -> {
    boolean person=Set.of("follow","block","mute").contains(op);
    if(op.equals("block")||op.equals("follow"))return relationship(op,me,id,name);
    if(person)require(!id.equals(me)&&exists("users",id)&&!blocked(me,id));
    String target=person?id:post(id,me).getString("author");
    if(op.equals("repost"))require(!exists("private",target));
    var edge=c(op).document(me+"~"+id);
    db.runTransaction(tx->{
     if(tx.get(edge).get().exists())tx.delete(edge);
     else{
      tx.set(edge,of("actor",me,"target",id,"time",now));
      if(!target.equals(me)&&Set.of("follow","like","repost").contains(op))
       tx.set(c("notifications").document(),of("user",target,"name",name,"text",op,"time",now));
     }return true;
    }).get();
   }
   case "message","chat" -> {
    require(!me.equals(id)&&exists("users",id)&&!blocked(me,id)&&!suspended(id));
    String room=me.compareTo(id)<0?me+"~"+id:id+"~"+me;
    var chat=c("rooms").document(room);
    if(op.equals("message")){
     require(!v.isEmpty()&&(!exists("restrictedChat",id)||exists("follow",id+"~"+me)));db.batch().set(chat,of("members",List.of(me,id),"time",now)).set(chat.collection("messages").document(),of("name",name,"text",v,"time",now,"sender",me)).commit().get();
    }else{
     var messages=new ArrayList<>(list(chat.collection("messages").orderBy("time",Query.Direction.DESCENDING)));Collections.reverse(messages);
     messages.forEach(m->rows.add(m.getData()));
    }
   }
   case "messages" -> {
    for(var room:list(c("rooms").whereArrayContains("members",me))){
     for(Object other:(List<?>)room.get("members"))if(!me.equals(other)&&!blocked(me,other.toString()))rows.add(of("peer",other,"name",ref("users",other.toString()).get().get().getString("name")));
    }
   }
   case "notifications" -> {
    var events=new ArrayList<>(list(c("notifications").whereEqualTo("user",me)));events.sort(Comparator.comparingLong(e->-e.getLong("time")));events.forEach(e->rows.add(e.getData()));
   }
   case "feed","following","thread","user","profile","search","bookmarks","likes","replies","myList" -> {
    Set<String> hide=new HashSet<>(targets("mute",me));hide.addAll(targets("block",me));
    if(!me.isEmpty())for(var r:c("block").whereEqualTo("target",me).get().get())hide.add(r.getString("actor"));
    for(var r:c("suspended").get().get())if(r.getLong("until")==null||r.getLong("until")>now)hide.add(r.getId());
    var follows=targets("follow",me);
    Set<String> privacy=new HashSet<>();
    for(var r:c("private").get().get())privacy.add(r.getId());
    if(op.equals("search")&&id.isBlank()){
     Map<String,Integer> tags=new HashMap<>();
     var pattern=java.util.regex.Pattern.compile("#[\\p{L}\\p{M}\\p{N}_]{1,64}");
     for(var post:list(c("posts").orderBy("time",Query.Direction.DESCENDING))){
      String writer=post.getString("author");
      if(hide.contains(writer)||privacy.contains(writer)||!"live".equals(post.getString("status"))||Boolean.TRUE.equals(post.getBoolean("sensitive"))||post.getLong("time")<now-86400000L)continue;
      var matches=pattern.matcher(post.getString("text").toLowerCase(Locale.ROOT));
      Set<String> seen=new HashSet<>();while(matches.find())if(seen.add(matches.group()))tags.merge(matches.group(),1,Integer::sum);
     }
     for(var rule:list(c("filters")))tags.keySet().removeIf(k->k.contains(rule.getString("word")));
     tags.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed()).limit(10).forEach(t->rows.add(of("tag",t.getKey(),"name",t.getKey(),"text",t.getValue()+" posts · 24h")));
     for(var u:list(c("users")))if(!hide.contains(u.getId())&&!u.getId().equals(me)&&!follows.contains(u.getId())&&rows.size()<15)rows.add(person(u));
     break;
    }
    if(op.equals("search")&&!id.startsWith("#")){
     for(var u:list(c("users")))if(!hide.contains(u.getId())&&u.getString("handle").contains(id.toLowerCase(Locale.ROOT)))rows.add(person(u));
     break;
    }
    String profile=op.equals("profile")?me:op.equals("user")?id:"";
    if(!profile.isEmpty()){require(!hide.contains(profile));rows.add(person(ref("users",profile).get().get()));}
    if(!profile.isEmpty()&&!allowed(me,profile))return of("rows",rows,"private",true);
    var likes=targets("like",me);var saves=targets("bookmark",me);
    var ignored=targets("ignore",me);
    var words=me.isEmpty()?null:ref("preferences",me).get().get();
    var muted=words!=null&&words.exists()?words.getString("words").split(","):new String[0];
    var custom=op.equals("myList")?targets("list_"+me,id):Set.<String>of();
    if(op.equals("thread"))post(id,me);
    boolean paged=op.equals("feed")||op.equals("following");
    Query timeline=c("posts").orderBy("time",Query.Direction.DESCENDING);
    if(paged&&data.containsKey("cursor")){
     var after=ref("posts",data.get("cursor")).get().get();require(after.exists());timeline=timeline.startAfter(after);
    }
    var entries=new ArrayList<>(list(timeline));
    String cursor=paged&&entries.size()==80?entries.get(79).getId():"";
    Map<String,DocumentSnapshot> authors=new HashMap<>();
    if(op.equals("thread")){
     var parent=post(id,me);var thread=new ArrayList<DocumentSnapshot>();thread.add(parent);
     thread.addAll(list(c("posts").whereEqualTo("parent",id)));
     thread.subList(1,thread.size()).sort(Comparator.comparingLong(p->-p.getLong("time")));
     entries.clear();
     for(var doc:thread)if(doc instanceof QueryDocumentSnapshot q)entries.add(q);
     var head=new HashMap<>(parent.getData());decorate(head,id,me,likes,saves);rows.add(head);
    }
    if(op.equals("feed")){
     var interest=me.isEmpty()?null:ref("interests",me).get().get();
     String[] topics=interest!=null&&interest.exists()?interest.getString("topics").split(","):new String[0];
     entries.sort(Comparator.comparingInt(e->follows.contains(e.getString("author"))?0:
       Arrays.stream(topics).anyMatch(t->!t.isBlank()&&e.getString("text").toLowerCase(Locale.ROOT).contains("#"+t))?1:2));
    }
    for(var p:entries){
     String author=p.getString("author"),key=p.getId();
     if(hide.contains(author)||!"live".equals(p.getString("status")))continue;
     if(privacy.contains(author)&&!author.equals(me)&&!follows.contains(author))continue;
     if(ignored.contains(key)||Arrays.stream(muted).anyMatch(w->!w.isBlank()&&p.getString("text").toLowerCase(Locale.ROOT).contains(w.strip())))continue;
     if(op.equals("likes")&&!likes.contains(key)||op.equals("replies")&&(!me.equals(author)||p.getString("parent").isEmpty()))continue;
     if(op.equals("myList")&&!custom.contains(author))continue;
     if(!profile.isEmpty()&&!profile.equals(author))continue;
     if(op.equals("following")&&!follows.contains(author))continue;
     if(op.equals("bookmarks")&&!saves.contains(key))continue;
     if(op.equals("search")&&!p.getString("text").toLowerCase(Locale.ROOT).contains(id.toLowerCase(Locale.ROOT)))continue;
     if(!Set.of("thread","likes","replies","bookmarks").contains(op)&&!p.getString("parent").isEmpty())continue;
     var item=new HashMap<>(p.getData());decorate(item,key,me,likes,saves);
     if(!authors.containsKey(author))authors.put(author,ref("users",author).get().get());
     var fresh=authors.get(author);
     if(fresh.exists()){item.put("name",fresh.getString("name")+"  @"+fresh.getString("handle"));item.put("badge",fresh.getData().getOrDefault("badge",""));}
     if(key.equals(id)&&op.equals("thread"))rows.add(0,item);else rows.add(item);
    }
    if(paged)return of("rows",rows,"cursor",cursor);
   }
   default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
  }
  return of("rows",rows);
 }
 String staffUid(String h)throws Exception{
  var t=token(h);var uid=t.getUid();
  require(t.getClaims().get("firebase") instanceof Map<?,?> claims&&"totp".equals(claims.get("sign_in_second_factor")));
  return uid;
 }
 @PostMapping("/admin/{action}")
 public Object staff(@PathVariable("action") String action,@RequestHeader(value="Authorization",required=false) String h,@RequestBody Map<String,String> input)throws Exception{
  String uid=staffUid(h);
  String role=ref("staff",uid).get().get().getString("role");
  require(role!=null&&Set.of("moderator","admin","super").contains(role));
  String id=input.getOrDefault("id",""),why=input.getOrDefault("reason","").strip();
  return new Moderation(this).run(role,uid,action,id,why);
 }
}
@Controller
class Dashboard {
 @GetMapping({"/privacy","/terms"})
 String policy(jakarta.servlet.http.HttpServletRequest request,Model model){
  model.addAttribute("privacy",request.getRequestURI().endsWith("privacy"));return "policy";
 }
 @GetMapping("/admin")
 String dashboard(Model model){model.addAttribute("key",System.getenv("FIREBASE_WEB_KEY"));return "admin";}
}
