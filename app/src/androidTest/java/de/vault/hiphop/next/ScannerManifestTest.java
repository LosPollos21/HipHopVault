package de.vault.hiphop.next;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.rule.GrantPermissionRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public final class ScannerManifestTest {
    @Rule public GrantPermissionRule cameraPermission = GrantPermissionRule.grant(Manifest.permission.CAMERA);

    @Test public void opensScannerAndReturnsCancellationFromItsOwnButton() {
        try (ActivityScenario<BarcodeScannerActivity> scenario =
                     ActivityScenario.launchActivityForResult(BarcodeScannerActivity.class)) {
            scenario.onActivity(activity -> {
                Button cancel = findCancel(activity.findViewById(android.R.id.content));
                assertNotNull(cancel);
                assertTrue(cancel.performClick());
            });
            assertEquals(Activity.RESULT_CANCELED, scenario.getResult().getResultCode());
        }
    }

    private static Button findCancel(View view) {
        if (view instanceof Button && "Abbrechen".contentEquals(((Button) view).getText()))
            return (Button) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = findCancel(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void scannerIsInternalAndHardwareIsOptional() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        PackageManager pm = context.getPackageManager();
        String pkg = context.getPackageName();
        assertFalse(pm.getActivityInfo(new ComponentName(context, BarcodeScannerActivity.class), 0).exported);
        FeatureInfo[] features = pm.getPackageInfo(pkg, PackageManager.GET_CONFIGURATIONS).reqFeatures;
        assertTrue(isOptional(features, PackageManager.FEATURE_CAMERA));
        assertTrue(isOptional(features, PackageManager.FEATURE_CAMERA_AUTOFOCUS));
    }

    private static boolean isOptional(FeatureInfo[] features, String name) {
        if (features == null) return false;
        for (FeatureInfo feature : features) {
            if (name.equals(feature.name)) return (feature.flags & FeatureInfo.FLAG_REQUIRED) == 0;
        }
        return false;
    }
}
