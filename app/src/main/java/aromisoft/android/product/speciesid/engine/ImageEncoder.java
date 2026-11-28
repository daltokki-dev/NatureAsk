package aromisoft.android.product.speciesid.engine;

import java.nio.FloatBuffer;
import java.util.Collections;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/**
 * BioCLIP 2.5 Mobile(FastViT) 이미지 인코더를 ONNX Runtime 으로 실행한다.
 *
 * 입력: [1, 3, 224, 224] float32, RGB 0~1. ImageNet 정규화는 모델 안에 들어 있어
 *       여기서 하지 않는다(모델 카드).
 * 출력: [1, 1024] 길이 1 임베딩. 그래도 한 번 더 길이를 맞춘다(fp16 반올림 오차 흡수).
 *
 * 세션은 프로세스에 하나만 둔다(NatureAskApp). Luna Talk 에서 Activity 마다 엔진을 만들다
 * 회전·폴드에서 죽던 문제를 처음부터 피한다.
 */
public final class ImageEncoder implements AutoCloseable {
    public static final int SIZE = 224;
    public static final int DIM = 1024;

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String inputName;

    public ImageEncoder(byte[] modelBytes, int threads) throws OrtException {
        env = OrtEnvironment.getEnvironment();
        session = env.createSession(modelBytes, options(threads));
        inputName = session.getInputNames().iterator().next();
    }

    /** v07: 큰 모델(약 300MB)은 바이트로 읽지 않고 파일 경로로 연다(메모리 두 배 사용 방지). */
    public ImageEncoder(String modelPath, int threads) throws OrtException {
        env = OrtEnvironment.getEnvironment();
        session = env.createSession(modelPath, options(threads));
        inputName = session.getInputNames().iterator().next();
    }

    private static OrtSession.SessionOptions options(int threads) throws OrtException {
        OrtSession.SessionOptions opt = new OrtSession.SessionOptions();
        opt.setIntraOpNumThreads(Math.max(1, threads));
        opt.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        return opt;
    }

    /** chw: 길이 3*224*224, 채널 우선(R 평면, G 평면, B 평면). 출력 차원은 모델에 따라 1024(소형)·768(큰 모델). */
    public synchronized float[] encode(float[] chw) throws OrtException {
        if (chw.length != 3 * SIZE * SIZE) throw new IllegalArgumentException("입력 크기 " + chw.length);
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), new long[]{1, 3, SIZE, SIZE});
             OrtSession.Result r = session.run(Collections.singletonMap(inputName, t))) {
            float[][] out = (float[][]) r.get(0).getValue();
            float[] e = out[0];
            double norm = 0;
            for (float v : e) {
                // 모델 출력이 NaN/무한대면 이후 계산이 모두 무너진다. 원인을 바로 알 수 있게 멈춘다.
                if (Float.isNaN(v) || Float.isInfinite(v)) {
                    throw new IllegalStateException("모델 출력에 NaN/무한대가 있다(모델 정밀도 문제)");
                }
                norm += (double) v * v;
            }
            norm = Math.sqrt(norm);
            if (norm > 0) for (int i = 0; i < e.length; i++) e[i] = (float) (e[i] / norm);
            return e;
        }
    }

    @Override
    public synchronized void close() {
        try {
            session.close();
        } catch (OrtException ignored) {
        }
    }
}
