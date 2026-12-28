package app.sitr.local;

import android.database.Cursor;
import android.net.Uri;
import android.os.Process;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,36})
public class SetupStatusTest {
    @Test public void passRequiresCurrentVerifiedPath() {
        for(int flags=0;flags<32;flags++){
            String view=SetupStatus.verdict((flags&1)!=0,(flags&2)!=0,(flags&4)!=0,
                    (flags&8)!=0,(flags&16)!=0,NetworkProbe.PASS);
            assertEquals(flags==3,view.equals("pass"));
        }
        assertEquals("fail",SetupStatus.verdict(true,true,false,false,false,NetworkProbe.FAIL));
        assertEquals("unknown",SetupStatus.verdict(true,true,false,false,false,NetworkProbe.UNKNOWN));
        assertEquals("bypass",SetupStatus.verdict(true,true,false,true,false,NetworkProbe.PASS));
    }
    @Test public void pendingChangesNeverPublishAStalePassOrHideABypass() {
        for(int flags=0;flags<64;flags++) {
            boolean live=(flags&1)!=0, locked=(flags&2)!=0, busy=(flags&4)!=0;
            boolean testing=(flags&8)!=0, bypass=(flags&16)!=0, limited=(flags&32)!=0;
            String value=SetupStatus.probeState(live,locked,busy,testing,bypass,limited,NetworkProbe.PASS);
            assertEquals(flags==3,"pass".equals(value));
            assertEquals(bypass,"bypass".equals(value));
            if (busy && !bypass) assertEquals("testing",value);
        }
    }
    @Test public void contactsCannotRenewExpiredOrIdleConsent() {
        long start=1_000L;
        SetupStatus.Session active=new SetupStatus.Session(start);
        for (long offset=5_000;offset<900_000;offset+=5_000)
            assertTrue(active.observed(start+offset));
        assertFalse(active.live(start+900_000L));
        assertFalse(active.observed(start+900_000L));
        SetupStatus.Session quiet=new SetupStatus.Session(start);
        assertTrue(quiet.observed(start+9_000L));
        assertTrue(quiet.live(start+38_999L));
        assertFalse(quiet.live(start+39_000L));
        assertFalse(quiet.observed(start+39_001L));
        assertFalse(quiet.live(start+41_000L));
    }

    @Test public void onlyShellAndNoOwnerMeansNoSession(){
        SetupStatus p=Robolectric.buildContentProvider(SetupStatus.class).create().get();
        Uri uri=Uri.parse("content://app.sitr.local.setup/v2");
        ShadowBinder.setCallingUid(10420);
        assertThrows(SecurityException.class,()->p.call("assigned",null,null));
        assertThrows(SecurityException.class,()->p.query(uri,null,null,null,null));
        Uri words=Uri.withAppendedPath(uri,"words");
        assertThrows(SecurityException.class,()->p.query(words,null,null,null,null));
        ShadowBinder.setCallingUid(Process.SHELL_UID);
        try(Cursor row=p.query(words,null,null,null,null)){
            assertTrue(row.moveToFirst());
            assertEquals(1,row.getColumnCount());
            assertEquals("words",row.getColumnName(0));
            assertEquals("unavailable",row.getString(0));
        }
        Uri legacy=Uri.parse("content://app.sitr.local.setup/v1");
        assertThrows(IllegalArgumentException.class,()->p.query(legacy,null,null,null,null));
        assertThrows(IllegalArgumentException.class,()->p.call("enable",null,null));
        p.call("assigned",null,null);
        try(Cursor row=p.query(uri,null,null,null,null)){
            assertTrue(row.moveToFirst());
            assertEquals(1,row.getColumnCount());
            assertEquals("unavailable",row.getString(0));
        }
        assertFalse(SetupStatus.viaAssistant(p.getContext()));
        p.call("end",null,null);
    }
}
