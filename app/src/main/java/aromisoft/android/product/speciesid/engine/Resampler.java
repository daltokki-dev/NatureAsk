package aromisoft.android.product.speciesid.engine;

/**
 * 사진 축소. PC(Pillow) 의 Image.resize(..., BILINEAR) 와 같은 계산을 Java 로 옮긴 것.
 *
 * 왜 필요한가(v05): Android 의 createScaledBitmap 은 큰 사진을 한 번에 줄일 때 주변 픽셀을 섞지 않아
 * 잔무늬가 깨진다(에일리어싱). 폰 사진(1000~2000px → 255px)에서 1위 정답이 PC 보다 16%p 낮았다.
 * Pillow 는 축소 배율만큼 넓은 삼각형 필터로 주변을 평균한다. 모델 평가·이름표가 모두 Pillow 기준이므로
 * 앱도 같은 값을 내야 한다.
 *
 * Pillow 12 libImaging/Resample.c 와 같은 규칙:
 *   - 필터: 삼각형(bilinear), 반경 1 × max(배율, 1)
 *   - 가로 먼저, 세로 나중. 중간 결과를 0~255 정수로 반올림·자르기
 *   - 계수는 22비트 고정소수점(PRECISION_BITS = 32 - 8 - 2)
 * JVM 테스트(ResamplerTest)가 Pillow 결과와 픽셀 단위로 같은지 확인한다.
 *
 * 안드로이드 API 를 쓰지 않는다(JVM 테스트용).
 */
public final class Resampler {
    private static final int PRECISION_BITS = 32 - 8 - 2;

    private Resampler() {}

    /** 한 축의 계수. bounds[2*i] = 시작, bounds[2*i+1] = 개수, kk[i*ksize + j] = 정수 계수. */
    private static final class Coeffs {
        final int ksize;
        final int[] bounds;
        final int[] kk;

        Coeffs(int ksize, int[] bounds, int[] kk) {
            this.ksize = ksize;
            this.bounds = bounds;
            this.kk = kk;
        }
    }

    private static double bilinear(double x) {
        if (x < 0.0) x = -x;
        return x < 1.0 ? 1.0 - x : 0.0;
    }

    /** precompute_coeffs + normalize_coeffs_8bpc. 출력 [from, from+count) 만 만든다(값은 전체 계산과 같다). */
    private static Coeffs coeffs(int inSize, int outSize, int from, int count) {
        double scale = (double) inSize / outSize;
        double filterscale = Math.max(scale, 1.0);
        double support = 1.0 * filterscale;
        int ksize = (int) Math.ceil(support) * 2 + 1;
        int[] bounds = new int[count * 2];
        int[] kk = new int[count * ksize];
        double[] k = new double[ksize];
        double ss = 1.0 / filterscale;
        for (int i = 0; i < count; i++) {
            int xx = from + i;
            double center = (xx + 0.5) * scale;
            int xmin = (int) (center - support + 0.5);   // C 의 (int) 와 같이 0 쪽으로 자른다
            if (xmin < 0) xmin = 0;
            int xmax = (int) (center + support + 0.5);
            if (xmax > inSize) xmax = inSize;
            xmax -= xmin;
            double ww = 0.0;
            for (int x = 0; x < xmax; x++) {
                double w = bilinear((x + xmin - center + 0.5) * ss);
                k[x] = w;
                ww += w;
            }
            for (int x = 0; x < xmax; x++) {
                double v = ww != 0.0 ? k[x] / ww : k[x];
                kk[i * ksize + x] = v < 0
                        ? (int) (-0.5 + v * (1 << PRECISION_BITS))
                        : (int) (0.5 + v * (1 << PRECISION_BITS));
            }
            bounds[i * 2] = xmin;
            bounds[i * 2 + 1] = xmax;
        }
        return new Coeffs(ksize, bounds, kk);
    }

    private static int clip8(int in) {
        if (in >= (1 << PRECISION_BITS << 8)) return 255;
        if (in <= 0) return 0;
        return in >> PRECISION_BITS;
    }

    /**
     * src(w×h, ARGB 정수) 를 nw×nh 로 줄인 결과에서 (left, top) 부터 cw×ch 만 잘라 돌려준다.
     * 전체를 줄인 뒤 자른 것과 픽셀이 같다(필요한 부분만 계산할 뿐이다). 알파는 255 로 둔다.
     */
    public static int[] resizeCrop(int[] src, int w, int h, int nw, int nh,
                                   int left, int top, int cw, int ch) {
        if (left < 0 || top < 0 || left + cw > nw || top + ch > nh) {
            throw new IllegalArgumentException("자르기 범위가 축소 크기를 벗어난다");
        }
        Coeffs hx = coeffs(w, nw, left, cw);
        Coeffs vy = coeffs(h, nh, top, ch);

        // 세로 계산에 필요한 원본 행 범위만 가로로 줄인다.
        int yFirst = vy.bounds[0];
        int yLast = vy.bounds[(ch - 1) * 2] + vy.bounds[(ch - 1) * 2 + 1];
        int rows = yLast - yFirst;
        int[] mid = new int[rows * cw * 3];
        int half = 1 << (PRECISION_BITS - 1);
        for (int y = 0; y < rows; y++) {
            int rowOff = (yFirst + y) * w;
            for (int x = 0; x < cw; x++) {
                int xmin = hx.bounds[x * 2];
                int xn = hx.bounds[x * 2 + 1];
                int kb = x * hx.ksize;
                int r = half, g = half, b = half;
                for (int i = 0; i < xn; i++) {
                    int p = src[rowOff + xmin + i];
                    int kv = hx.kk[kb + i];
                    r += ((p >> 16) & 0xff) * kv;
                    g += ((p >> 8) & 0xff) * kv;
                    b += (p & 0xff) * kv;
                }
                int o = (y * cw + x) * 3;
                mid[o] = clip8(r);
                mid[o + 1] = clip8(g);
                mid[o + 2] = clip8(b);
            }
        }

        int[] out = new int[cw * ch];
        for (int y = 0; y < ch; y++) {
            int ymin = vy.bounds[y * 2] - yFirst;
            int yn = vy.bounds[y * 2 + 1];
            int kb = y * vy.ksize;
            for (int x = 0; x < cw; x++) {
                int r = half, g = half, b = half;
                for (int i = 0; i < yn; i++) {
                    int o = ((ymin + i) * cw + x) * 3;
                    int kv = vy.kk[kb + i];
                    r += mid[o] * kv;
                    g += mid[o + 1] * kv;
                    b += mid[o + 2] * kv;
                }
                out[y * cw + x] = 0xff000000 | (clip8(r) << 16) | (clip8(g) << 8) | clip8(b);
            }
        }
        return out;
    }
}
