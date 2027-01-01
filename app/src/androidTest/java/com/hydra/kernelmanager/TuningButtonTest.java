package com.hydra.kernelmanager;

import android.view.View;
import android.widget.FrameLayout;
import androidx.test.core.app.ActivityScenario;
import org.junit.Test;
import static org.junit.Assert.*;

public class TuningButtonTest {
    private View button(MainActivity a,String name) {
        try {
            java.lang.reflect.Field field=MainActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            return (View)field.get(a);
        }catch(Exception e){throw new AssertionError(e);}
    }
    @Test public void tuningActionsShareWorkspaceAfterRecreation(){
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            for(int pass=0;pass<2;pass++){
                if(pass==1)scenario.recreate();
                scenario.onActivity(a->{
                    View cancel=button(a,"cancelFab");
                    assertTrue(cancel.getParent() instanceof FrameLayout);
                    for(String name:new String[]{"restoreFab","applyFab"}){
                        View button=button(a,name);
                        assertSame(cancel.getParent(),button.getParent());
                        assertEquals(View.GONE,button.getVisibility());
                        FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)button.getLayoutParams();
                        assertEquals(((FrameLayout.LayoutParams)cancel.getLayoutParams()).bottomMargin,p.bottomMargin);
                        assertEquals(((FrameLayout.LayoutParams)cancel.getLayoutParams()).getMarginStart(),p.getMarginEnd());
                    }
                });
            }
        }
    }
}
