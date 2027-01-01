package com.hydra.kernelmanager;
import android.view.*;
import android.widget.*;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.core.app.ActivityScenario;
import com.hydra.kernelmanager.profiles.*;
import com.hydra.kernelmanager.settings.Appearance;
import org.junit.Test;
import static org.junit.Assert.*;
public class EditorButtonTest {
 private java.lang.reflect.Field field(String name)throws Exception{
   java.lang.reflect.Field f=MainActivity.class.getDeclaredField(name);f.setAccessible(true);return f;
 }
 private boolean hasExit(View v){
   if(v instanceof TextView&&"Exit editor".contentEquals(((TextView)v).getText()))return true;
   if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++)if(hasExit(g.getChildAt(i)))return true;}
   return false;
 }
 @Test public void lightModeButtons() {
   android.content.Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
   Appearance.Theme old=Appearance.currentTheme(c);
   Appearance.selectTheme(c,Appearance.Theme.LIGHT);
   try(ActivityScenario<MainActivity> scene=ActivityScenario.launch(MainActivity.class)){
     scene.onActivity(a->{try{
       ViewGroup row=(ViewGroup)field("floatingActions").get(a);
       assertFalse(row.getClipChildren());assertFalse(row.getClipToPadding());
       for(String key:new String[]{"restoreFab","applyFab"})assertSame(row,((View)field(key).get(a)).getParent());
       TuningProfile p=TuningProfile.create("Trial","test",java.util.Collections.singletonMap("/proc/sys/vm/swappiness","70"));
       field("editingProfile").set(a,p);field("profileDraft").set(a,new ProfileDraft(p.values));field("selected").setInt(a,3);
       java.lang.reflect.Method render=MainActivity.class.getDeclaredMethod("render");render.setAccessible(true);render.invoke(a);
       View exit=(View)field("cancelFab").get(a);
       assertEquals(View.VISIBLE,exit.getVisibility());assertEquals("Exit profile editor",exit.getContentDescription());
       assertFalse(hasExit((View)field("content").get(a)));
       assertTrue(exit.hasOnClickListeners());
     }catch(Exception e){throw new AssertionError(e);}});
   }finally{Appearance.selectTheme(c,old);}
 }
}