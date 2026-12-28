package app.sitr.local;

import android.app.AlertDialog;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,36})
public class SitrSearchTest {
    @Test public void literalUrlInputDoesNotChangeDestinationOrSafety() {
        assertNull(SitrSearch.destination("  "));
        assertNull(SitrSearch.destination("صور مثيرة"));
        assertNull(SitrSearch.destination("Movie p.o.r.n reviews"));
        String input="https://example.org/?q=hello&safe=off#images";
        Uri destination=SitrSearch.destination(input);
        assertEquals("https",destination.getScheme());
        assertEquals("www.google.com",destination.getHost());
        assertEquals("/search",destination.getPath());
        assertEquals("active",destination.getQueryParameter("safe"));
        assertEquals(input,destination.getQueryParameter("q"));
        assertNull(destination.getFragment());
    }

    @Test public void controlRequiresConfirmationAndTargetsOnlyTheChosenBrowser() {
        try (var controller=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host=controller.get();
            var shadow=shadowOf(host);
            while(shadow.getNextStartedActivity()!=null) { /* clear startup guide */ }
            for(SearchPolicy.Browser browser:SearchPolicy.Browser.values()) {
                SitrSearch.test(host,browser);
                assertNull(shadow.getNextStartedActivity());
                var dialog=ShadowAlertDialog.getLatestAlertDialog();
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                shadowOf(android.os.Looper.getMainLooper()).idle();
                var intent=shadow.getNextStartedActivity();
                assertNotNull(intent);
                assertEquals(browser.pkg,intent.getPackage());
                assertEquals("www.google.com",intent.getData().getHost());
                assertEquals("2",intent.getData().getQueryParameter("udm"));
                assertEquals("sitr-word-check-731",intent.getData().getQueryParameter("q"));
            }
        }
    }

    @Test public void imageSearchIsPrivateAndNavigationIsClosed() {
        assertEquals("gallery.html",ImageSearchActivity.route("GET",Uri.parse(ImageSearchActivity.INDEX),true));
        for(String file:new String[]{"gallery.css","gallery.js","vision.js","count","tile/0","tile/23"}) {
            Uri route=Uri.parse(ImageSearchActivity.ORIGIN+file);
            assertEquals(file,ImageSearchActivity.route("GET",route,false));
            assertEquals("",ImageSearchActivity.route("GET",route,true));
            assertEquals("",ImageSearchActivity.route("POST",route,false));
        }
        for(String uri:new String[]{"https://sitr.invalid.evil/vision.js","https://sitr.invalid/tile/24",
                "https://sitr.invalid/%2e%2e/vision.js","file:///android_asset/vision/gallery.js",
                "https://sitr.invalid/tile/0?q=test","https://example.com/","content://example/0"}) {
            assertEquals("",ImageSearchActivity.route("GET",Uri.parse(uri),false));
        }
        try (var controller=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host=controller.get();
            var shadow=shadowOf(host);
            while(shadow.getNextStartedActivity()!=null) { /* clear startup guide */ }
            SitrSearch.show(host);
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            EditText input=field(dialog.getWindow().getDecorView());
            ViewGroup body=(ViewGroup)input.getParent();
            android.widget.Button images=null;
            for(int i=0;i<body.getChildCount();i++)if(body.getChildAt(i) instanceof android.widget.Button b)images=b;
            assertNotNull(images);
            input.setText("PoRnO");
            images.performClick();
            assertNull(shadow.getNextStartedActivity());
            input.setText("زهور");
            images.performClick();
            var intent=shadow.getNextStartedActivity();
            assertEquals(ImageSearchActivity.class.getName(),intent.getComponent().getClassName());
            assertNull(intent.getData());
            assertEquals("زهور",intent.getStringExtra(ImageSearchActivity.QUERY));
            assertEquals("",input.getText().toString());
        }
    }

    private static EditText field(View view) {
        if(view instanceof EditText)return (EditText)view;
        if(view instanceof ViewGroup parent) for(int i=0;i<parent.getChildCount();i++) {
            EditText input=field(parent.getChildAt(i));
            if(input!=null)return input;
        }
        return null;
    }

    @Test public void blockedQueryStaysInDialogAndDoesNotLaunchAnotherApp() {
        try (var controller=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host=controller.get();
            var shadow=shadowOf(host);
            while(shadow.getNextStartedActivity()!=null) { /* clear startup guide */ }
            SitrSearch.show(host);
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            EditText input=field(dialog.getWindow().getDecorView());
            assertNotNull(input);
            assertFalse(input.isSaveEnabled());
            for(String blocked:new String[]{"hot","HOT","Hot","Hot Model Pictures","hot girl swim pic",
                    "porno","PoRnO","صور porno","free porno images"}) {
                input.setText(blocked);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                assertNull(shadow.getNextStartedActivity());
                assertTrue(dialog.isShowing());
            }
            input.setText("صور إِبــاحية");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertNull(shadow.getNextStartedActivity());
            assertTrue(dialog.isShowing());
            input.setText("علاج إدمان الإباحية");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertEquals("علاج إدمان الإباحية",shadow.getNextStartedActivity().getData().getQueryParameter("q"));
        }
    }
}
