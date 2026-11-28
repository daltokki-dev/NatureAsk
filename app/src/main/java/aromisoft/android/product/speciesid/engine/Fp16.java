package aromisoft.android.product.speciesid.engine;

/**
 * IEEE 754 반정밀도(fp16) ↔ float 변환. 팩의 이름표·대분류표가 fp16 으로 저장된다.
 * v09: 서버로 보내는 특징값도 fp16(리틀엔디언)이다(서버 inc/common.inc.php half_to_float 가 읽는다).
 */
public final class Fp16 {
    private Fp16() {}

    public static float toFloat(short h) {
        int bits = h & 0xffff;
        int sign = (bits >>> 15) & 0x1;
        int exp = (bits >>> 10) & 0x1f;
        int mant = bits & 0x3ff;
        int out;
        if (exp == 0) {
            if (mant == 0) {
                out = sign << 31;                       // ±0
            } else {
                // 비정규수: 정규화해서 float 지수로 옮긴다.
                int e = -1;
                do {
                    e++;
                    mant <<= 1;
                } while ((mant & 0x400) == 0);
                mant &= 0x3ff;
                out = (sign << 31) | ((127 - 15 - e) << 23) | (mant << 13);
            }
        } else if (exp == 0x1f) {
            out = (sign << 31) | 0x7f800000 | (mant << 13);   // Inf / NaN
        } else {
            out = (sign << 31) | ((exp - 15 + 127) << 23) | (mant << 13);
        }
        return Float.intBitsToFloat(out);
    }

    /** 리틀엔디언 fp16 바이트 배열을 float 배열로 바꾼다. */
    public static float[] decodeLE(byte[] bytes, int count) {
        if (bytes.length < count * 2) {
            throw new IllegalArgumentException("fp16 데이터가 짧다: " + bytes.length + " < " + count * 2);
        }
        float[] out = new float[count];
        for (int i = 0; i < count; i++) {
            int lo = bytes[2 * i] & 0xff;
            int hi = bytes[2 * i + 1] & 0xff;
            out[i] = toFloat((short) ((hi << 8) | lo));
        }
        return out;
    }

    /** float → fp16(가장 가까운 값으로 반올림, 짝수 쪽). 넘치면 ±Inf, 아주 작으면 비정규수·0. */
    public static short fromFloat(float f) {
        int bits = Float.floatToIntBits(f);
        int sign = (bits >>> 16) & 0x8000;
        int val = (bits & 0x7fffffff);
        if (val >= 0x7f800000) {                       // Inf / NaN
            return (short) (sign | 0x7c00 | (val > 0x7f800000 ? 0x200 : 0));
        }
        if (val >= 0x477ff000) return (short) (sign | 0x7c00);   // 65520 이상은 넘침
        if (val < 0x38800000) {                         // 비정규수 영역(2^-14 미만)
            if (val < 0x33000000) return (short) sign;  // 2^-25 미만은 0
            int e = val >>> 23;
            int m = (val & 0x7fffff) | 0x800000;
            int shift = 113 - e + 13;                   // 0x38800000 = 2^-14 → 지수 113
            int half = m >>> shift;
            int rem = m & ((1 << shift) - 1);
            int mid = 1 << (shift - 1);
            if (rem > mid || (rem == mid && (half & 1) != 0)) half++;
            return (short) (sign | half);
        }
        int e = (val >>> 23) - 112;                     // float 지수(127) → half 지수(15)
        int m = val & 0x7fffff;
        int half = (e << 10) | (m >>> 13);
        int rem = m & 0x1fff;
        if (rem > 0x1000 || (rem == 0x1000 && (half & 1) != 0)) half++;   // 올림이 지수로 넘어가도 맞다
        return (short) (sign | half);
    }

    /** float 배열 → 리틀엔디언 fp16 바이트. */
    public static byte[] encodeLE(float[] v) {
        byte[] out = new byte[v.length * 2];
        for (int i = 0; i < v.length; i++) {
            short h = fromFloat(v[i]);
            out[2 * i] = (byte) h;
            out[2 * i + 1] = (byte) (h >>> 8);
        }
        return out;
    }
}
