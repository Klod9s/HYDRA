package com.hydra.kernelmanager.ui;

import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;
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
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            Context signature=new ContextThemeWrapper(target,R.style.Theme_Hydra_Signature);
            Context minimal=new ContextThemeWrapper(target,R.style.Theme_Hydra_Classic);
            ImageView logo=SignatureStyle.wordmark(signature);
            assertTrue(logo.getDrawable() instanceof BitmapDrawable);
            assertNull(logo.getImageTintList());
            assertNotNull(SignatureStyle.wordmark(minimal).getImageTintList());
            AlertDialog dialog=new MaterialAlertDialogBuilder(signature)
                    .setTitle("Review").setMessage("Check selected settings")
                    .setPositiveButton("Apply",null).setNegativeButton("Cancel",null).create();
            // Inflate the real Material layout without needing a window token or root access.
            dialog.create();
            ProfileDialogStyle.decorate(dialog);
            assertTrue(Appearance.signatureTheme(dialog.getContext()));
            TextView title=dialog.findViewById(androidx.appcompat.R.id.alertTitle);
            assertEquals(0xff2cff05,title.getCurrentTextColor());
            assertEquals(0xff2cff05,dialog.getButton(DialogInterface.BUTTON_POSITIVE).getCurrentTextColor());
            assertEquals(signature.getColor(R.color.hydra_signature_on_surface),
                    dialog.getButton(DialogInterface.BUTTON_NEGATIVE).getCurrentTextColor());
            assertEquals(signature.getColor(R.color.hydra_signature_on_surface),
                    ProfileDialogStyle.nameField(signature,"Game").getCurrentTextColor());
        });
    }

    @Test public void cardAndDialogSurfaceHasGreenFillAndBrighterRim(){
        Context target=InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context signature=new ContextThemeWrapper(target,R.style.Theme_Hydra_Signature);
        Drawable panel=SignatureStyle.panel(signature);
        Bitmap image=Bitmap.createBitmap(320,180,Bitmap.Config.ARGB_8888);
        try{
            panel.setBounds(0,0,320,180);
            panel.draw(new Canvas(image));
            int center=image.getPixel(160,90);
            assertTrue(Color.green(center)>Color.red(center)+10);
            assertTrue(Color.green(center)>Color.blue(center)+10);
            assertTrue(Color.green(image.getPixel(160,0))>Color.green(center));
        }finally{
            image.recycle();
        }
    }
}
