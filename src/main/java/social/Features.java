package social;
import com.google.cloud.firestore.*;
import com.google.firebase.cloud.FirestoreClient;
import java.util.*;
import static java.util.Map.of;
import static social.Server.require;

abstract class Features {
 final Firestore db=FirestoreClient.getFirestore();
 abstract CollectionReference c(String type);
 abstract DocumentReference ref(String type,String key);
 abstract boolean blocked(String a,String b)throws Exception;
 abstract boolean exists(String type,String key)throws Exception;
 abstract DocumentSnapshot post(String id,String uid)throws Exception;
 abstract List<QueryDocumentSnapshot> list(Query q)throws Exception;
 abstract Map<String,Object> person(DocumentSnapshot u);
 static boolean valid(String h){return h.matches("[a-z][a-z0-9_]{2,23}")&&!Set.of("admin","support","veyluno","heymivo","moderator").contains(h);}
 boolean allowed(String me,String other)throws Exception{
  return me.equals(other)||!exists("private",other)||(!me.isEmpty()&&exists("follow",me+"~"+other));
 }
 Object relationship(String op,String me,String id,String name)throws Exception{
  require(!me.equals(id)&&ref("users",id).get().get().exists());
  String edge=me+"~"+id,reverse=id+"~"+me;
  var block=c("block").document(edge);
  return db.runTransaction(tx->{
   if(op.equals("block")){
    if(tx.get(block).get().exists())tx.delete(block);
    else{
     tx.set(block,of("actor",me,"target",id));
     for(String t:List.of("follow","requests"))for(String k:List.of(edge,reverse))tx.delete(c(t).document(k));
    }
    return of("done",true);
   }
   require(!tx.get(block).get().exists()&&!tx.get(c("block").document(reverse)).get().exists());
   var follow=c("follow").document(edge);var pending=c("requests").document(edge);
   if(tx.get(follow).get().exists()||tx.get(pending).get().exists()){
    tx.delete(follow);tx.delete(pending);return of("state","Follow");
   }
   boolean restricted=tx.get(ref("private",id)).get().exists();
   tx.set(restricted?pending:follow,of("actor",me,"target",id));
   tx.set(c("notifications").document(),of("user",id,"name",name,"text",restricted?"Requested to follow you":"Started following you","time",System.currentTimeMillis()));
   return of("state",restricted?"Requested":"Following");
  }).get();
 }
 void decorate(Map<String,Object> item,String id,String me,Set<String> likes,Set<String> saves)throws Exception{
  item.put("post",true);item.put("id",id);item.put("liked",likes.contains(id));item.put("saved",saves.contains(id));
  String quote=(String)item.get("quote");
  if(quote!=null&&!quote.isBlank()){
   try{var src=post(quote,me);item.put("quoted",src.getString("name")+" · "+src.getString("text"));}
   catch(org.springframework.web.server.ResponseStatusException denied){item.put("quoted","Post unavailable");}
  }
 }
 Object publish(String op,String me,String id,String v,String name,Map<String,String> data)throws Exception{
  String[] parts=op.equals("series")?v.split("\n---\n",-1):new String[]{v};
  require(parts.length<=10);
  String parent=op.equals("reply")?id:"";
  String quote=op.equals("post")?id:"";
  String target="";
  if(!id.isEmpty()){
   var src=post(id,me);target=src.getString("author");
   if(!quote.isEmpty())require(!exists("private",target));
   if(!parent.isEmpty()&&!target.equals(me)){
    String who=src.getString("who");require(!"none".equals(who)&&(!"following".equals(who)||exists("follow",target+"~"+me)));
   }
  }
  String who=data.getOrDefault("who","all");require(Set.of("all","following","none").contains(who));
  var batch=db.batch();long now=System.currentTimeMillis();
  for(String part:parts){
   require(!part.isBlank()&&part.length()<=500);
   var ref=c("posts").document();
   var fields=new HashMap<String,Object>(of("author",me,"name",name,"text",part,"time",now++,"status","live","parent",parent,"quote",quote,"who",who,"ai","yes".equals(data.get("ai"))));
   if(!data.getOrDefault("assets","").isEmpty()){
    var keys=Arrays.asList(data.get("assets").split(","));
    require(op.equals("post")&&keys.size()<=4);
    boolean video=false;
    for(String key:keys){
     var asset=ref("assets",key).get().get();
     require(me.equals(asset.getString("owner"))&&Set.of("image","video").contains(asset.getString("kind")));
     if("video".equals(asset.getString("kind")))video=true;
    }
    String alt=data.getOrDefault("alt","");require(alt.length()<=500&&(!video||keys.size()==1));
    fields.put("assets",keys);fields.put("alt",alt);fields.put("video",video);
   }
   if(op.equals("poll")){
    var options=Arrays.stream(data.getOrDefault("options","").split("\n")).map(String::strip).filter(x->!x.isEmpty()).distinct().toList();
    require(options.size()>=2&&options.size()<=4&&options.stream().allMatch(x->x.length()<=80));
    fields.put("options",options);
   }
   batch.set(ref,fields);parent=ref.getId();
  }
  if(!target.isEmpty())batch.set(c("notifications").document(),of("user",target,"name",name,"text",op.equals("reply")?"Replied to your post":"Quoted your post","time",now));
  batch.commit().get();return of("id",parent);
 }
 Object extra(String op,String me,String id,String value,String name,Map<String,String> data)throws Exception{
  List<Object> rows=new ArrayList<>();
  switch(op){
   case "details" -> {
    var u=ref("users",me).get().get();
    var p=ref("preferences",me).get().get();
    return of("user",u.getData(),"private",exists("private",me),"chat",exists("restrictedChat",me),"words",p.exists()?p.getString("words"):"");
   }
   case "privacy" -> {
    var b=db.batch();
    for(String type:List.of("private","restrictedChat")){
     var doc=ref(type,me);if("yes".equals(data.get(type)))b.set(doc,of("active",true));else b.delete(doc);
    }
    b.set(ref("preferences",me),of("words",value.toLowerCase(Locale.ROOT)));b.commit().get();
   }
   case "followers","followingPeople","requests","blocked","muted" -> {
    boolean inbound=op.equals("followers")||op.equals("requests");
    String type=switch(op){case "requests"->"requests";case "blocked"->"block";case "muted"->"mute";default->"follow";};
    for(var edge:list(c(type).whereEqualTo(inbound?"target":"actor",me))){
     String uid=edge.getString(inbound?"actor":"target");
     var u=ref("users",uid).get().get();if(u.exists())rows.add(person(u));
    }
   }
   case "accept","decline","removeFollower" -> {
    require(ref("users",id).get().get().exists());
    var request=c("requests").document(id+"~"+me);var follow=c("follow").document(id+"~"+me);
    db.runTransaction(tx->{
     if(op.equals("accept")){
      require(tx.get(request).get().exists());tx.set(follow,of("actor",id,"target",me));
     }
     if(op.equals("removeFollower"))tx.delete(follow);else tx.delete(request);return true;
    }).get();
   }
   case "history" -> {
    var p=post(id,me);
    for(var version:list(p.getReference().collection("history").orderBy("time",Query.Direction.DESCENDING)))rows.add(version.getData());
   }
   case "vote" -> {
    var p=post(id,me);int choice=Integer.parseInt(value);
    require(p.get("options") instanceof List<?> options&&choice>=0&&choice<options.size());
    var vote=p.getReference().collection("votes").document(me);
    db.runTransaction(tx->{require(!tx.get(vote).get().exists());tx.create(vote,of("choice",choice));tx.update(p.getReference(),"votes"+choice,FieldValue.increment(1));return true;}).get();
   }
   case "ignore" -> {post(id,me);c("ignore").document(me+"~"+id).set(of("actor",me,"target",id)).get();}
   case "addList" -> {
    require(value.matches("[a-zA-Z0-9_-]{1,32}")&&ref("users",id).get().get().exists()&&!blocked(me,id));
    var member=c("list_"+me).document(value+"~"+id);
    if(member.get().get().exists())member.delete().get();else member.set(of("actor",value,"target",id)).get();
   }
   case "lists" -> {
    Set<String> names=new TreeSet<>();for(var doc:list(c("list_"+me)))names.add(doc.getString("actor"));
    for(String n:names)rows.add(of("list",n,"name",n));
   }
   case "reports","status" -> {
    for(var r:list(c("reports").whereEqualTo(op.equals("reports")?"reporter":"author",me))){
     if(op.equals("status")&&Set.of("open","keep").contains(r.getString("status")))continue;
     rows.add(of("name",r.getString("status"),"text",r.getId()+" · "+r.getData().getOrDefault("decision","Review pending"),"case",r.getId()));
    }
   }
   case "appeal" -> {
    var r=ref("reports",id).get().get();
    require(me.equals(r.getString("author"))&&!value.isBlank()&&!Set.of("open","keep").contains(r.getString("status")));
    ref("appeals",id).create(of("reason",value,"author",me,"status","open","reviewer",r.getString("reviewer"))).get();
   }
   case "tickets" -> {
    for(var r:list(c("tickets").whereEqualTo("uid",me)))rows.add(of("name",r.getString("type"),"text",r.getId()+" · "+r.getString("status")));
   }
   case "ticket" -> {
    require(Set.of("Export","Correction","Deletion","Grievance").contains(id)&&!value.isBlank());
    var t=c("tickets").document();t.create(of("uid",me,"type",id,"details",value,"status","Pending identity review","time",System.currentTimeMillis())).get();
    return of("reference",t.getId());
   }
   default -> {return null;}
  }
  return of("rows",rows);
 }
}
