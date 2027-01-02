// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import android.view.View;
import android.widget.TextView;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

public class AdvisorWarningTest {
    @Test public void warningKeepsTextAndWrapsBesideIcon(){
        android.app.Instrumentation inst=InstrumentationRegistry.getInstrumentation();
        inst.runOnMainSync(()->{
            TextView label=new TextView(inst.getTargetContext());
            String message="Uneven frame pacing. Retest after changes.";
            label.setText(message);
            label.setTextSize(16);
            AdvisorActivity.markWarning(label);
            int width=Math.round(180*label.getResources().getDisplayMetrics().density);
            label.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
            label.layout(0,0,width,label.getMeasuredHeight());
            assertNotNull(label.getCompoundDrawablesRelative()[0]);
            assertTrue(label.getCompoundDrawablePadding()>0);
            assertEquals(message,label.getText().toString());
            assertTrue(label.getLineCount()>1);
            assertEquals(message.length(),label.getLayout().getLineEnd(label.getLineCount()-1));
        });
    }
}
