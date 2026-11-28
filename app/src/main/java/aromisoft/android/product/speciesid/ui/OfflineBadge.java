package aromisoft.android.product.speciesid.ui;

import android.net.ConnectivityManager;
import android.net.Network;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.hybrid.HybridAi;

/**
 * "✈ Offline · runs on this phone": a small badge that appears while the phone has no internet,
 * so it is obvious (also on video) that the answer came from the phone alone.
 */
public final class OfflineBadge implements DefaultLifecycleObserver {
    private final AppCompatActivity act;
    private final TextView badge;
    private ConnectivityManager.NetworkCallback callback;

    private OfflineBadge(AppCompatActivity act, TextView badge) {
        this.act = act;
        this.badge = badge;
    }

    public static void bind(AppCompatActivity act, TextView badge) {
        if (badge == null) return;
        act.getLifecycle().addObserver(new OfflineBadge(act, badge));
    }

    private void update() {
        badge.setVisibility(HybridAi.isOnline(act) ? View.GONE : View.VISIBLE);
    }

    @Override
    public void onStart(@NonNull LifecycleOwner owner) {
        update();
        ConnectivityManager cm = act.getSystemService(ConnectivityManager.class);
        if (cm == null) return;
        callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                NatureAskApp.onMain(OfflineBadge.this::update);
            }

            @Override
            public void onLost(@NonNull Network network) {
                NatureAskApp.onMain(OfflineBadge.this::update);
            }

            @Override
            public void onCapabilitiesChanged(@NonNull Network network,
                                              @NonNull android.net.NetworkCapabilities caps) {
                NatureAskApp.onMain(OfflineBadge.this::update);
            }
        };
        try {
            cm.registerDefaultNetworkCallback(callback);
        } catch (RuntimeException e) {
            callback = null;
        }
    }

    @Override
    public void onStop(@NonNull LifecycleOwner owner) {
        ConnectivityManager cm = act.getSystemService(ConnectivityManager.class);
        if (cm != null && callback != null) {
            try {
                cm.unregisterNetworkCallback(callback);
            } catch (RuntimeException ignored) {
                // already gone
            }
        }
        callback = null;
    }
}
