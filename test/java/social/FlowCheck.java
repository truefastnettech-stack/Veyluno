package social;
import com.google.firebase.*;
import com.google.auth.oauth2.*;
import java.util.*;
import static java.util.Map.of;
public class FlowCheck {
 static Server s;
 static Object call(String action,String user,String target,String body)throws Exception{
  return s.dispatch(action,user,target,body,of());
 }
 static List<?> feed(String user)throws Exception{return (List<?>)((Map<?,?>)call("feed",user,"","")).get("rows");}
 static void check(boolean x){if(!x)throw new AssertionError();}
 interface Action {void run()throws Exception;}
 static void denied(Action a)throws Exception{
  try{a.run();throw new AssertionError("Access granted");}catch(Exception e){
   Throwable t=e;while(t.getCause()!=null)t=t.getCause();
   if(!(t instanceof org.springframework.web.server.ResponseStatusException))throw e;
  }
 }
 public static void main(String[] args)throws Exception{
  check("127.0.0.1:8097".equals(System.getenv("FIRESTORE_EMULATOR_HOST")));
  FirebaseApp.initializeApp(FirebaseOptions.builder().setProjectId("demo-social-test").setCredentials(GoogleCredentials.create(new AccessToken("owner",new Date(System.currentTimeMillis()+600000)))).build());
  s=new Server();
  var codes=new EmailCode(s);
  var challenge=s.ref("emailChallenges","alice");
  challenge.set(of("hash","valid","expires",1000,"tries",0)).get();
  for(int n=0;n<5;n++)check(!codes.redeem("alice","wrong",1));
  check(!codes.redeem("alice","valid",1));
  challenge.update("tries",0).get();
  check(!codes.redeem("alice","valid",1000));
  check(codes.redeem("alice","valid",999));
  check(!codes.redeem("alice","valid",999));
  System.out.println("Code expiry, lockout and single use passed");
  for(String id:List.of("alice","bob","carl"))call("save",id,id,id);
  denied(()->call("save","bob","alice","bob"));
  s.dispatch("privacy","alice","","",of("private","yes"));
  String id=(String)((Map<?,?>)call("post","alice","","hello")).get("id");
  check(feed("").isEmpty());
  call("follow","bob","alice","");
  check(feed("bob").isEmpty());call("accept","alice","bob","");
  check(feed("bob").size()==1);
  denied(()->call("repost","bob",id,""));
  denied(()->call("delete","bob",id,""));
  call("block","alice","bob","");check(feed("bob").isEmpty());
  call("block","alice","bob","");check(feed("bob").isEmpty());
  call("privacy","alice","","");
  String poll=(String)((Map<?,?>)s.dispatch("poll","bob","","Question",of("options","a\nb"))).get("id");
  call("vote","alice",poll,"0");denied(()->call("vote","alice",poll,"1"));
  call("series","bob","","first\n---\nsecond");
  check(feed("").size()==3);
  var report=(String)((Map<?,?>)call("report","alice",poll,"test")).get("reference");
  var m=new Moderation(s);
  denied(()->m.run("moderator","carl","ban",report,"No"));
  denied(()->m.run("moderator","carl","staff","",""));
  m.run("moderator","carl","remove",report,"review");
  check(feed("").size()==2);
  call("appeal","bob",report,"review again");
  denied(()->m.run("moderator","carl","restore",report,"own decision"));
  m.run("admin","other","restore",report,"reviewed");
  check(feed("").size()==3);
  check(s.c("audit").get().get().size()==2);
  s.ref("verification","alice").set(of("status","pending","name","alice","handle","alice","requested","blue","proof",List.of("photo"))).get();
  s.ref("assets","photo").set(of("owner","alice","kind","proof")).get();
  denied(()->m.run("moderator","carl","approve","alice","test"));
  denied(()->m.run("admin","alice","approve","alice","test"));
  m.run("admin","other","approve","alice","test");
  check("blue".equals(s.ref("users","alice").get().get().getString("badge")));
  check(s.ref("assets","photo").get().get().contains("purgeAt"));
  call("save","alice","alice","Alice changed");
  check("revoked".equals(s.ref("verification","alice").get().get().getString("status")));
  call("post","bob","","#Test #Test");
  check(call("search","","","").toString().contains("#test"));
  System.out.println("Badge permissions, expiry scheduling, rename and trends passed");
  System.out.println("Privacy, ownership, username, poll, thread, report, roles, appeal and audit passed");
 }
}
