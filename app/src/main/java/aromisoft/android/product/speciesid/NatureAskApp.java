package aromisoft.android.product.speciesid;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import aromisoft.android.product.speciesid.engine.ImageEncoder;
import aromisoft.android.product.speciesid.pack.ModelInfo;
import aromisoft.android.product.speciesid.pack.Pack;
import aromisoft.android.product.speciesid.pack.PackStore;

/**
 * 프로세스 단위 엔진 보관소. 모델 세션과 팩은 프로세스에 하나만 둔다.
 * (Luna Talk v5: Activity 재생성 때 엔진을 다시 만들다 죽던 문제를 구조로 막는다)
 *
 * 모든 무거운 작업(모델·팩 로드, 판별, DB)은 worker() 단일 스레드에서 한다.
 * 같은 세션을 동시에 두 번 돌리지 않으므로 별도 잠금이 필요 없다.
 */
public class NatureAskApp extends Application {
    private static final String TAG = "NatureAsk";

    public enum State { LOADING, READY, FAILED }

    public interface Listener {
        void onEngineState(State state);
    }

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "natureask-worker");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static NatureAskApp instance;

    private volatile State state = State.LOADING;
    private volatile String error;
    private volatile ImageEncoder encoder;
    private volatile Pack pack;
    private volatile String modelId;
    private PackStore store;

    /** 판별 한 번에 쓰는 모델·팩 묶음(판별 중에 팩을 바꿔도 처음 받은 묶음을 끝까지 쓴다). */
    public static final class Engine {
        public final ImageEncoder encoder;
        public final Pack pack;
        public final String modelId;
        public final boolean large;

        Engine(ImageEncoder encoder, Pack pack, String modelId, boolean large) {
            this.encoder = encoder;
            this.pack = pack;
            this.modelId = modelId;
            this.large = large;
        }
    }

    private final List<Listener> listeners = new ArrayList<>();

    public static NatureAskApp get() {
        return instance;
    }

    public static ExecutorService worker() {
        return WORKER;
    }

    public static void onMain(Runnable r) {
        MAIN.post(r);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        AppLang.apply(this);   // Korean by default; switchable in the menu
        // v12 Firebase App Check(Gemini API 보호). 실패해도 오프라인 판별은 그대로 동작한다.
        aromisoft.android.product.speciesid.hybrid.AppCheckSetup.install(this);
        // Remote Config: cloud model names and routing switches (defaults are built in).
        aromisoft.android.product.speciesid.hybrid.RemoteSettings.init();
        // v12 폰 안 Gemini Nano 를 미리 올려 둔다(첫 확인 시간 단축). 모델이 없는 폰은 조용히 넘어간다.
        aromisoft.android.product.speciesid.hybrid.HybridAi.warmUp();
        store = new PackStore(this);
        WORKER.execute(this::loadEngine);
    }

    private void loadEngine() {
        long t0 = System.currentTimeMillis();
        try {
            byte[] model = ModelInfo.readModel(this);
            modelId = ModelInfo.id(this, model);
            store.installBundled(modelId);
            // 처음 실행이면 폰의 국가 설정으로 지역 팩을 고른다(위치 권한 없이). 메뉴에서 바꿀 수 있다.
            if (store.activePackId() == null) store.setActivePackId(PackStore.defaultPackId(this));
            pack = store.loadActive(modelId);
            int threads = Math.min(4, Math.max(1, Runtime.getRuntime().availableProcessors() / 2));
            encoder = new ImageEncoder(model, threads);
            setState(State.READY, null);
            Log.i(TAG, "엔진 준비 " + (System.currentTimeMillis() - t0) + "ms, 팩 "
                    + pack.manifest.packId + " " + pack.manifest.version
                    + ", 종 " + pack.manifest.speciesCount + ", 모델 " + modelId);
        } catch (Throwable e) {
            Log.e(TAG, "엔진 준비 실패", e);
            setState(State.FAILED, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** 팩을 새로 설치한 뒤 다시 불러온다. worker 스레드에서 부른다. */
    public void reloadPack() {
        try {
            pack = store.loadActive(modelId);
            setState(State.READY, null);
        } catch (Exception e) {
            Log.e(TAG, "팩 다시 불러오기 실패", e);
            setState(State.FAILED, e.getMessage());
        }
    }

    private void setState(State s, String err) {
        state = s;
        error = err;
        List<Listener> copy;
        synchronized (listeners) {
            copy = new ArrayList<>(listeners);
        }
        MAIN.post(() -> {
            for (Listener l : copy) l.onEngineState(s);
        });
    }

    /** 등록하자마자 현재 상태를 한 번 알려 준다(메인 스레드). */
    public void addListener(Listener l) {
        synchronized (listeners) {
            listeners.add(l);
        }
        State s = state;
        MAIN.post(() -> l.onEngineState(s));
    }

    public void removeListener(Listener l) {
        synchronized (listeners) {
            listeners.remove(l);
        }
    }

    public State state() {
        return state;
    }

    public String error() {
        return error;
    }

    /** 지금 판별에 쓸 모델·팩 묶음. */
    public Engine engine() {
        return new Engine(encoder, pack, modelId, false);
    }

    /** 종 이름·상세를 읽는 팩. */
    public Pack pack() {
        return pack;
    }

    public String modelId() {
        return modelId;
    }

    public PackStore store() {
        return store;
    }
}
