package app.sitr.local;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;

/** Private launcher shortcut. Only the dialog can supply a search query. */
public final class SearchActivity extends LocalizedActivity {
    private AlertDialog search;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        SetupStatus.Reading status=new SetupStatus.Reading(this,new Policy(this),
                new PinStore(this),RouteChecks.of(this));
        if(!status.trusted || !"ready".equals(status.pin) || status.busy || MainActivity.promptOpen()
                || (!status.enforced && !SearchPolicy.enabled(this))) {
            startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        search=SitrSearch.show(this,this::finish);
    }

    @Override protected void onDestroy() {
        if(search!=null && search.isShowing())search.dismiss();
        super.onDestroy();
    }
}
