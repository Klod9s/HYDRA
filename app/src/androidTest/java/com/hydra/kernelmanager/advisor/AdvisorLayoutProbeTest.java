package com.hydra.kernelmanager.advisor;
import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import org.junit.Test;
import java.util.*;
import java.io.*;
import java.lang.reflect.*;
import static org.junit.Assert.*;
public class AdvisorLayoutProbeTest {
    static final String KEY=com.hydra.kernelmanager.root.GpuLimitTransaction.PATH+"/max_freq";
    SessionStatistics stats(int fps)throws Exception{
        StringBuilder csv=new StringBuilder("SESSION INFO\nDevice,Phone\nMeta Build fingerprint,build\nMeta Kernel,kernel\nMeta HYDRA recording,"+UUID.randomUUID()+"\nPERFORMANCE READINGS\nTime,Time (ms),App,FPS,FPS Source,Access Mode,Thermal Status,GPU Load (%),GPU Frequency (MHz)\n");
        for(int i=0;i<=300;i++)csv.append(i+","+i*1000+",game,"+fps+",SF Counter,ROOT,0,35,600\n");
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes("UTF-8")));
    }
    KernelRecord record(int cap){
        String value=KEY+"\t"+cap+"000000\n";
        return new KernelRecord(value+"@elapsed\t100",value+"@elapsed\t300100",value,300);
    }
    void collect(View v,List<TextView> list){
        if(v.getVisibility()!=View.VISIBLE)return;
        if(v instanceof TextView)list.add((TextView)v);
        if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++)collect(g.getChildAt(i),list);}
    }
    @Test public void historyNoteFitsWithoutChangingSelection()throws Exception{
        SessionStatistics current=stats(60);
        TrialHistory.Run a=new TrialHistory.Run(current,record(600),1);
        TrialHistory.Run b=new TrialHistory.Run(stats(56),record(550),1);
        TrialHistory history=new TrialHistory();history.add(a);history.add(b);
        TrialContext context=TrialContext.match(history,a);
        AdvisorPlan.Item item=new AdvisorPlan.Item(new SessionRecommendations.Trial(SessionRecommendations.Direction.LOWER,KEY,"GPU",600000000,550000000,"Try one step.","Check FPS.",SessionRecommendations.Confidence.MODERATE,false));
        try(ActivityScenario<AdvisorActivity> scenario=ActivityScenario.launch(AdvisorActivity.class)){
            scenario.onActivity(activity->{
                try{
                    Class<?> clazz=Class.forName(AdvisorActivity.class.getName()+"$RecommendationView");
                    Constructor<?> ctor=clazz.getDeclaredConstructors()[0];ctor.setAccessible(true);
                    LinearLayout panel=new LinearLayout(activity);panel.setOrientation(LinearLayout.VERTICAL);
                    Object view=ctor.newInstance(activity,panel,current,record(600),null,"Game");
                    Field field=clazz.getDeclaredField("context");field.setAccessible(true);field.set(view,context);
                    Method checklist=clazz.getDeclaredMethod("checklist",List.class);checklist.setAccessible(true);
                    checklist.invoke(view,Collections.singletonList(item));
                    for(int dp:new int[]{264,360,520}){
                        int width=(int)(activity.getResources().getDisplayMetrics().density*dp);
                        panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                        panel.layout(0,0,width,panel.getMeasuredHeight());
                        List<TextView> texts=new ArrayList<>();collect(panel,texts);
                        assertTrue(texts.stream().anyMatch(t->t instanceof CheckBox&&((CheckBox)t).isChecked()&&t.isEnabled()));
                        for(String expected:new String[]{item.transition(),TrialContext.NOTICE,"Worse results in similar gameplay"}){
                            TextView t=texts.stream().filter(v->expected.equals(v.getText().toString())).findFirst().orElseThrow(()->new AssertionError(expected));
                            assertTrue(t.getWidth()>0&&t.getHeight()>0);
                            android.text.Layout layout=t.getLayout();assertNotNull(layout);
                            assertTrue(layout.getLineBottom(layout.getLineCount()-1)<=t.getHeight());
                            for(int i=0;i<layout.getLineCount();i++)assertEquals(0,layout.getEllipsisCount(i));
                        }
                    }
                }catch(Exception e){throw new AssertionError(e);}
            });
        }
    }
}