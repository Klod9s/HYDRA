package com.hydra.kernelmanager.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.View;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;
import android.widget.LinearLayout;
import com.google.android.material.button.MaterialButton;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hydra.kernelmanager.R;
import com.hydra.kernelmanager.settings.Appearance;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SignatureStyleInstrumentedTest {
    @Test public void pickerFollowsThemeShapeAndPalette(){
        Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            String[] names={"HYDRA","Light","Dark"};
            for(Appearance.Theme selected:Appearance.Theme.values()){
                Configuration config=new Configuration(target.getResources().getConfiguration());
                config.uiMode=(config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                        | (selected==Appearance.Theme.LIGHT ? Configuration.UI_MODE_NIGHT_NO
                        : Configuration.UI_MODE_NIGHT_YES);
                Context host=new ContextThemeWrapper(target.createConfigurationContext(config),
                        selected==Appearance.Theme.HYDRA ? R.style.Theme_Hydra_Signature : R.style.Theme_Hydra_Classic);
                assertEquals(selected,Appearance.currentTheme(host));
                java.util.List<Appearance.Theme> clicks=new java.util.ArrayList<>();
                LinearLayout row=SignatureStyle.themePicker(host,selected,clicks::add);
                assertEquals(3,row.getChildCount());
                boolean hydra=selected==Appearance.Theme.HYDRA;
                float density=host.getResources().getDisplayMetrics().density;
                android.graphics.drawable.GradientDrawable background=(android.graphics.drawable.GradientDrawable)row.getBackground();
                assertEquals(Math.round((hydra?24:6)*density),background.getCornerRadius(),0.01f);
                int track=background.getColor().getDefaultColor();
                if(selected==Appearance.Theme.HYDRA)assertTrue(Color.green(track)>Color.red(track));
                else assertEquals(Color.red(track),Color.green(track));
                int width=Math.round(264*host.getResources().getDisplayMetrics().density);
                row.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                row.layout(0,0,width,row.getMeasuredHeight());
                for(int i=0;i<3;i++){
                    MaterialButton button=(MaterialButton)row.getChildAt(i);
                    assertEquals(names[i],button.getText().toString());
                    assertEquals(selected.ordinal()==i,button.isSelected());
                    assertEquals(button.isSelected(),button.getStrokeWidth()>0);
                    int accent=SignatureStyle.accent(host);
                    assertEquals(accent,button.getStrokeColor().getDefaultColor());
                    assertEquals(Appearance.color(host,R.color.hydra_on_surface),button.getCurrentTextColor());
                    assertEquals(androidx.core.graphics.ColorUtils.setAlphaComponent(accent,31),
                            button.getRippleColor().getDefaultColor());
                    int fill=button.getBackgroundTintList().getDefaultColor();
                    if(!button.isSelected())assertEquals(Color.TRANSPARENT,fill);
                    else if(selected==Appearance.Theme.HYDRA)assertTrue(Color.green(fill)>Color.red(fill));
                    else assertEquals(host.getColor(R.color.hydra_surface),fill);
                    assertEquals(Math.round((hydra?21:6)*density),button.getCornerRadius());
                    assertTrue(button.getHeight()>=Math.round(42*density));
                    assertTrue(Math.abs(button.getWidth()-row.getChildAt(0).getWidth())<=1);
                    button.performClick();
                }
                assertEquals(java.util.Arrays.asList(Appearance.Theme.values()),clicks);
            }
        });
    }

    @Test public void signatureThemeOverridesOnlyTheVisualPalette(){
        Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context minimal=new ContextThemeWrapper(target,R.style.Theme_Hydra_Classic);
        Context signature=new ContextThemeWrapper(target,R.style.Theme_Hydra_Signature);
        assertFalse(Appearance.signatureTheme(minimal));
        assertTrue(Appearance.signatureTheme(signature));
        assertEquals(ContextCompat.getColor(minimal,R.color.hydra_card),Appearance.color(minimal,R.color.hydra_card));
        assertEquals(ContextCompat.getColor(signature,R.color.hydra_signature_card),Appearance.color(signature,R.color.hydra_card));
        assertEquals(ContextCompat.getColor(signature,R.color.hydra_signature_primary),Appearance.color(signature,R.color.hydra_primary));
        assertEquals(0xff2cff05,SignatureStyle.accent(signature));
        assertEquals(0xff2cff05,SignatureStyle.choiceTint(signature)
                .getColorForState(new int[]{android.R.attr.state_enabled,android.R.attr.state_checked},0));
        assertEquals(6,SignatureStyle.corner(minimal,6,14));
        assertEquals(14,SignatureStyle.corner(signature,6,14));
        assertNotNull(SignatureStyle.page(signature));
        assertNotNull(SignatureStyle.surface(signature,Appearance.color(signature,R.color.hydra_card),
                Appearance.color(signature,R.color.hydra_outline),14));
    }

    @Test public void signatureLogoAndDialogActionsUseTheAppliedTheme(){
        Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
        HydraLogoView.prepare(target.getResources());
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Context signature=new ContextThemeWrapper(target,R.style.Theme_Hydra_Signature);
            Context minimal=new ContextThemeWrapper(target,R.style.Theme_Hydra_Classic);
            View logo=SignatureStyle.wordmark(signature);
            assertTrue(logo instanceof HydraLogoView);
            assertNotNull(((ImageView)SignatureStyle.wordmark(minimal)).getImageTintList());
            logo.layout(0,0,528,174);
            ((HydraLogoView)logo).setMotionEnabled(false);
            Bitmap frame=Bitmap.createBitmap(528,174,Bitmap.Config.ARGB_8888);
            try{
                logo.draw(new Canvas(frame));
                assertEquals(0,Color.alpha(frame.getPixel(0,0)));
                int lit=0;
                for(int y=0;y<174;y+=4)for(int x=0;x<528;x+=4){
                    int pixel=frame.getPixel(x,y);
                    if(Color.alpha(pixel)>100 && Color.green(pixel)>100)lit++;
                }
                assertTrue("The logo should remain visible when motion is off",lit>100);
            }finally{frame.recycle();}
            AlertDialog dialog=new MaterialAlertDialogBuilder(signature)
                    .setTitle("Review").setMessage("Check selected settings")
                    .setPositiveButton("Apply",null).setNegativeButton("Cancel",null).create();
            // Inflate the real Material layout without needing a window token or root access.
            dialog.create();
            ProfileDialogStyle.decorate(dialog);
            assertTrue(Appearance.signatureTheme(dialog.getContext()));
            TextView title=dialog.findViewById(androidx.appcompat.R.id.alertTitle);
            assertEquals(signature.getColor(R.color.hydra_signature_on_surface),title.getCurrentTextColor());
            assertEquals(0xff2cff05,dialog.getButton(DialogInterface.BUTTON_POSITIVE).getCurrentTextColor());
            assertEquals(signature.getColor(R.color.hydra_signature_on_surface),
                    dialog.getButton(DialogInterface.BUTTON_NEGATIVE).getCurrentTextColor());
            assertEquals(signature.getColor(R.color.hydra_signature_on_surface),
                    ProfileDialogStyle.nameField(signature,"Game").getCurrentTextColor());
        });
    }

    @Test public void aboutFitsNarrowScreensInBothThemesWithoutStartingChecks(){
        Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            for(int style:new int[]{R.style.Theme_Hydra_Classic,R.style.Theme_Hydra_Signature}){
                Context context=new ContextThemeWrapper(target,style);
                AboutPage page=new AboutPage(context,()->{},message->fail(message));
                int width=Math.round(288*context.getResources().getDisplayMetrics().density);
                page.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                page.layout(0,0,width,page.getMeasuredHeight());
                java.util.ArrayList<View> found=new java.util.ArrayList<>();
                page.findViewsWithText(found,"Check for updates",View.FIND_VIEWS_WITH_TEXT);
                assertFalse(found.isEmpty());
                for(View v:found)assertTrue(v.getWidth()>0 && v.getWidth()<=width);
                found.clear();
                page.findViewsWithText(found,"HYDRA Kernel Manager",View.FIND_VIEWS_WITH_TEXT);
                assertEquals(1,found.size());
                TextView title=(TextView)found.get(0);
                assertEquals(Appearance.signatureTheme(context),title.getCompoundDrawablesRelative()[0]!=null);
                found.clear();
                page.findViewsWithText(found,"How Advisor works",View.FIND_VIEWS_WITH_TEXT);
                assertTrue(found.isEmpty());
                for(String label:new String[]{"BUY ME A COFFEE","GITHUB","REPORT ISSUE","Check for updates","Third-party notices","View license"}){
                    found.clear();
                    page.findViewsWithText(found,label,View.FIND_VIEWS_WITH_TEXT);
                    int buttons=0;
                    for(View v:found){
                        if(!(v instanceof MaterialButton) || !label.contentEquals(((MaterialButton)v).getText()))continue;
                        buttons++;
                        if(Appearance.currentTheme(context)==Appearance.Theme.LIGHT){
                            MaterialButton action=(MaterialButton)v;
                            assertEquals(label,Math.round(context.getResources().getDisplayMetrics().density),action.getStrokeWidth());
                            assertEquals(label,Color.TRANSPARENT,action.getBackgroundTintList().getDefaultColor());
                            assertEquals(label,0f,action.getElevation(),0f);
                            org.junit.Assert.assertNull(action.getStateListAnimator());
                        }
                    }
                    assertEquals(label,1,buttons);
                }
            }
        });
    }

    @Test public void pageHasDirectionalLightAndSubtleGreenCards(){
        Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context signature=new ContextThemeWrapper(target,R.style.Theme_Hydra_Signature);
        Bitmap image=Bitmap.createBitmap(360,740,Bitmap.Config.ARGB_8888);
        try{
            Canvas canvas=new Canvas(image);
            Drawable page=SignatureStyle.page(signature);
            page.setBounds(0,0,360,740);
            page.draw(canvas);
            int light=image.getPixel(342,89);
            assertTrue(Color.green(light)>Color.green(image.getPixel(18,89))+12);
            assertTrue(Color.green(light)>Color.green(image.getPixel(342,720))+20);
            assertTrue(Color.blue(image.getPixel(18,460))>Color.blue(image.getPixel(342,460))+4);
            Drawable card=SignatureStyle.card(signature);
            for(Drawable panel:new Drawable[]{card, SignatureStyle.panel(signature)}){
                image.eraseColor(Color.TRANSPARENT);
                panel.setBounds(0,0,320,180);
                panel.draw(canvas);
                int center=image.getPixel(160,90);
                int redGap=Color.green(center)-Color.red(center);
                int blueGap=Color.green(center)-Color.blue(center);
                assertTrue(redGap>=7 && redGap<=19);
                assertTrue(blueGap>=3 && blueGap<=14);
                assertTrue(Color.green(center)<48);
                assertTrue(Color.green(image.getPixel(160,0))>Color.green(center));
                if(panel==card)assertTrue(Color.alpha(center)<255);
                else assertEquals(255,Color.alpha(center));
            }
        }finally{image.recycle();}
    }
}
