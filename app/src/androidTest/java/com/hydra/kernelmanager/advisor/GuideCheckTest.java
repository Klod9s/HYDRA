package com.hydra.kernelmanager.advisor;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.appcompat.app.AlertDialog;
import org.junit.Test;
import static org.junit.Assert.*;
public class GuideCheckTest {
 @Test public void openAndCloseGuide() throws Exception {
  try(ActivityScenario<AdvisorActivity> scenario=ActivityScenario.launch(AdvisorActivity.class)){
   boolean[] done={false};
   for(int i=0;i<60&&!done[0];i++){
    Thread.sleep(200);
    scenario.onActivity(a->{
     try{
      java.lang.reflect.Field busy=AdvisorActivity.class.getDeclaredField("busy");
      busy.setAccessible(true);
      if(busy.getBoolean(a))return;
      java.util.ArrayList<View> found=new java.util.ArrayList<>();
      a.getWindow().getDecorView().findViewsWithText(found,"How Advisor works",View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
      assertEquals(1,found.size());
      assertTrue(found.get(0).performClick());
      java.lang.reflect.Field dialogs=AdvisorActivity.class.getDeclaredField("activeDialogs");
      dialogs.setAccessible(true);
      for(Object d:(java.util.Set<?>)dialogs.get(a)){
       AlertDialog dialog=(AlertDialog)d;
       if(!dialog.isShowing())continue;
       found.clear();
       dialog.getWindow().getDecorView().findViewsWithText(found,"What history means",View.FIND_VIEWS_WITH_TEXT);
       if(!found.isEmpty()){dialog.getButton(-1).performClick();done[0]=true;break;}
      }
      assertTrue(done[0]);
     }catch(ReflectiveOperationException e){throw new AssertionError(e);}
    });
   }
   assertTrue(done[0]);
  }
 }
}