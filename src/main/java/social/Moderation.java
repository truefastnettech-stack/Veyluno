package social;

import com.google.cloud.firestore.*;
import java.util.*;
import static social.Server.require;
import static java.util.Map.of;

final class Moderation {
 final Server s;
 final long now=System.currentTimeMillis();
 Moderation(Server s){this.s=s;}
 DocumentReference ref(String collection,String key){return s.ref(collection,key);}
 Object run(String role,String uid,String action,String id,String why)throws Exception{
  boolean owner="super".equals(role),admin=owner||"admin".equals(role);
  require(admin||role.equals("moderator"));
  require(why.length()<=500&&id.length()<=160);
  var log=s.c("audit").document();
  var record=of("actor",uid,"action",action,"id",id,"reason",why,"time",now);
  String read=switch(action){
   case "queue"->"reports";
   case "appeals","posts","users"->action;
   case "audit","filters","verification"->{require(admin);yield action;}
   case "tickets","staff","config"->{require(owner);yield action;}
   default->"";
  };
  if(!read.isEmpty()){
   log.create(record).get();
   Query q=s.c(read);
   if(action.equals("queue")||action.equals("appeals"))q=q.whereEqualTo("status","open");
   if(action.equals("audit")||action.equals("posts"))q=q.orderBy("time",Query.Direction.DESCENDING);
   List<Map<String,Object>> rows=new ArrayList<>();
   for(var doc:s.list(q)){
    var row=new HashMap<>(doc.getData());row.put("key",doc.getId());
    if(action.equals("verification")){var proofs=(List<?>)row.remove("proof");row.put("count",proofs==null?0:proofs.size());}rows.add(row);
   }
   if(action.equals("queue"))rows.sort(Comparator.<Map<String,Object>>comparingLong(m->-(long)m.getOrDefault("severity",1L)).thenComparingLong(m->(long)m.getOrDefault("due",Long.MAX_VALUE)));
   return rows;
  }
  require(!why.isBlank());
  if(action.equals("logout")){
   require(admin&&!s.exists("staff",id));log.create(record).get();
   com.google.firebase.auth.FirebaseAuth.getInstance().revokeRefreshTokens(id);return of();
  }
  s.db.runTransaction(tx->{
   switch(action){
    case "approve","reject","revokeBadge" -> {
     require(admin&&!id.equals(uid));
     var verification=ref("verification",id);var r=tx.get(verification).get();
     var user=ref("users",id);var u=tx.get(user).get();var penalties=tx.get(ref("penalties",id)).get();
     boolean grant=action.equals("approve"),revoke=action.equals("revokeBadge");
     require((revoke?"approved":"pending").equals(r.getString("status")));
     if(grant)require(r.getString("name").equals(u.getString("name"))&&r.getString("handle").equals(u.getString("handle"))&&(!penalties.exists()||penalties.getLong("count")==0));
     for(Object proof:(List<?>)r.get("proof")){
      var asset=ref("assets",proof.toString());boolean present=tx.get(asset).get().exists();require(present||!grant);
     }
     if(!revoke)for(Object proof:(List<?>)r.get("proof"))tx.update(ref("assets",proof.toString()),"purgeAt",now+Verification.MONTH);
     tx.update(user,"badge",grant?r.getString("requested"):"");
     tx.update(verification,"status",grant?"approved":revoke?"revoked":"rejected","reason",why,"reviewer",uid,"decisionTime",now);
    }
    case "claim","keep","remove","warn","suspend","ban","sensitive" -> {
     var ref=ref("reports",id);var r=tx.get(ref).get();
     require("open".equals(r.getString("status")));
     String target=r.getString("author");
     require(!uid.equals(target)&&!uid.equals(r.getString("reporter")));
     require(r.getString("claimed")==null||uid.equals(r.getString("claimed"))||owner);
     if(action.equals("claim")){tx.update(ref,"claimed",uid);break;}
     if(action.equals("remove")||action.equals("sensitive")){
      var p=ref("posts",r.getString("target"));require("live".equals(tx.get(p).get().getString("status")));
      tx.update(p,action.equals("remove")?"status":"sensitive",action.equals("remove")?"removed":true,"case",id);
     }
     if(action.equals("suspend")||action.equals("ban")){
      require(admin||action.equals("suspend"));
      require(!tx.get(ref("staff",target)).get().exists());
      var ban=ref("suspended",target);var previous=tx.get(ban).get();
      require(!previous.exists()||previous.getLong("until")!=null&&previous.getLong("until")<now);
      tx.set(ban,of("reason",why,"case",id,"until",action.equals("ban")?Long.MAX_VALUE:now+604800000L));
     }
     if(action.equals("warn")){
      var penalty=ref("penalties",target);var previous=tx.get(penalty).get();
      long strikes=previous.exists()?previous.getLong("count")+1:1;
      long until=strikes==2?now+86400000:strikes>=3?now+604800000:0;
      tx.set(penalty,of("count",strikes,"until",until,"review",strikes>=4,"case",id));
     }
     tx.update(ref,"status",action,"decision",why,"reviewer",uid);
     tx.create(s.c("notifications").document(),of("user",r.getString("reporter"),"text","Report "+id+" · "+action,"name","Safety","time",now));
    }
    case "restore","uphold" -> {
     var appeal=ref("appeals",id);var a=tx.get(appeal).get();var report=ref("reports",id);var r=tx.get(report).get();
     require("open".equals(a.getString("status"))&&!uid.equals(a.getString("reviewer"))&&!uid.equals(a.getString("author"))&&!uid.equals(r.getString("reporter")));
     String outcome=r.getString("status");
     if(outcome.equals("ban"))require(admin);
     if(action.equals("restore")){
      String target=r.getString("author");
      if(outcome.equals("warn")){
       var p=ref("penalties",target);var old=tx.get(p).get();require(id.equals(old.getString("case")));
       tx.update(p,"count",old.getLong("count")-1,"until",0L,"review",false);
      }else if(outcome.equals("ban")||outcome.equals("suspend")){
       var b=ref("suspended",target);require(id.equals(tx.get(b).get().getString("case")));tx.delete(b);
      }else{
       var p=ref("posts",r.getString("target"));var original=tx.get(p).get();require(id.equals(original.getString("case"))&&!"deleted".equals(original.getString("status")));
       tx.update(p,outcome.equals("remove")?"status":"sensitive",outcome.equals("remove")?"live":false);
      }
      tx.update(report,"status","restored","decision",why);
     }
     tx.update(appeal,"status",action,"decision",why,"decidedBy",uid);
    }
    case "filter" -> {require(admin&&!id.isBlank());tx.create(s.c("filters").document(),of("word",id.toLowerCase(Locale.ROOT),"time",now));}
    case "unfilter" -> {require(admin);tx.delete(ref("filters",id));}
    case "assignAdmin","assignModerator","revoke" -> {
     require(owner&&!id.equals(uid));var staff=ref("staff",id);var old=tx.get(staff).get();
     require(!old.exists()||!"super".equals(old.getString("role")));
     if(action.equals("revoke"))tx.delete(staff);
     else{require(tx.get(ref("users",id)).get().exists());tx.set(staff,of("role",action.equals("assignAdmin")?"admin":"moderator","time",now));}
    }
    case "maintenance","resume","minimum" -> {
     require(owner);
     if(action.equals("minimum")){require(id.matches("[0-9]{1,6}"));tx.set(ref("config","app"),of("min",Long.parseLong(id)),SetOptions.merge());}
     else tx.set(ref("config","app"),of("maintenance",action.equals("maintenance")),SetOptions.merge());
    }
    case "resolve" -> {require(owner);tx.update(ref("tickets",id),"status",why);}
    default -> require(false);
   }
   tx.create(log,record);return true;
  }).get();return of();
 }
}
