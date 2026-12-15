package com.hydra.kernelmanager.ui;

import android.content.Context;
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
        assertEquals(6,SignatureStyle.corner(minimal,6,14));
        assertEquals(14,SignatureStyle.corner(signature,6,14));
        assertNotNull(SignatureStyle.page(signature));
        assertNotNull(SignatureStyle.surface(signature,Appearance.color(signature,R.color.hydra_card),
                Appearance.color(signature,R.color.hydra_outline),14));
    }
}
