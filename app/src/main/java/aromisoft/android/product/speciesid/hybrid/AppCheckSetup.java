package aromisoft.android.product.speciesid.hybrid;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.firebase.FirebaseApp;
import com.google.firebase.appcheck.FirebaseAppCheck;
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory;
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory;

import aromisoft.android.product.speciesid.BuildConfig;

/**
 * v12 Firebase App Check. Firebase AI Logic(Gemini API) 호출을 이 앱에서 온 것으로 증명한다.
 *  - 출시 빌드: Play Integrity.
 *  - 디버그 빌드(대회 제출용 APK 포함): 디버그 제공자.
 *    local.properties 의 natureask.appCheckDebugSecret 에 Firebase 콘솔에 등록한 디버그 토큰을 넣으면
 *    모든 설치가 그 토큰을 쓴다(심사위원 폰처럼 logcat 을 볼 수 없는 곳에서도 동작).
 *    값이 없으면 라이브러리가 설치마다 토큰을 만들고 logcat 에 찍는다(DebugAppCheckProvider 태그).
 */
public final class AppCheckSetup {
    private static final String TAG = "AppCheck";

    // firebase-appcheck-debug 가 디버그 토큰을 보관하는 곳(StorageHelper). 라이브러리 버전이 바뀌면 확인한다(20.1.0 기준).
    private static final String DEBUG_PREFS = "com.google.firebase.appcheck.debug.store.%s";
    private static final String DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET";

    private AppCheckSetup() {}

    public static void install(Context c) {
        try {
            FirebaseApp app = FirebaseApp.getApps(c).isEmpty()
                    ? FirebaseApp.initializeApp(c) : FirebaseApp.getInstance();
            if (app == null) {
                Log.e(TAG, "Firebase 설정이 없다(app/google-services.json 확인)");
                return;
            }
            FirebaseAppCheck appCheck = FirebaseAppCheck.getInstance(app);
            if (BuildConfig.APPCHECK_DEBUG) {
                String secret = BuildConfig.APPCHECK_DEBUG_SECRET;
                if (secret != null && !secret.isEmpty()) seedDebugSecret(c, app, secret);
                appCheck.installAppCheckProviderFactory(DebugAppCheckProviderFactory.getInstance());
                Log.i(TAG, "App Check: 디버그 제공자" + (secret == null || secret.isEmpty()
                        ? "(토큰은 logcat 의 DebugAppCheckProvider 줄)" : "(고정 토큰)"));
            } else {
                appCheck.installAppCheckProviderFactory(PlayIntegrityAppCheckProviderFactory.getInstance());
            }
        } catch (Throwable t) {
            // Firebase 가 없어도 오프라인 판별은 그대로 동작해야 한다.
            Log.e(TAG, "App Check 설정 실패", t);
        }
    }

    private static void seedDebugSecret(Context c, FirebaseApp app, String secret) {
        SharedPreferences p = c.getSharedPreferences(
                String.format(DEBUG_PREFS, app.getPersistenceKey()), Context.MODE_PRIVATE);
        if (!secret.equals(p.getString(DEBUG_SECRET_KEY, null))) {
            p.edit().putString(DEBUG_SECRET_KEY, secret).apply();
        }
    }
}
