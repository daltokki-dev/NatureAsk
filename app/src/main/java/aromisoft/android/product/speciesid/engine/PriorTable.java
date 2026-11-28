package aromisoft.android.product.speciesid.engine;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 출현 확률표 log P(종 | 격자 칸, 월). 형식은 docs/PACK_FORMAT.md 의 prior_cell_month.bin.
 *
 * 위치는 격자 칸 번호로만 다룬다. 정확한 좌표는 칸 번호를 구한 뒤 버린다(인수인계서 5장 1단계).
 */
public final class PriorTable {
    public final int rows;
    public final int cols;
    public final int months;
    public final int n;
    public final float lat0;
    public final float lon0;
    public final float gridDeg;
    public final float step;
    private final byte[] hasData;   // [cell*months + m]
    private final byte[] q;         // [((cell*months)+m)*n + row], logP = -q*step
    private final int qOffset;

    private PriorTable(int rows, int cols, int months, int n, float lat0, float lon0, float gridDeg,
                       float step, byte[] hasData, byte[] q, int qOffset) {
        this.rows = rows;
        this.cols = cols;
        this.months = months;
        this.n = n;
        this.lat0 = lat0;
        this.lon0 = lon0;
        this.gridDeg = gridDeg;
        this.step = step;
        this.hasData = hasData;
        this.q = q;
        this.qOffset = qOffset;
    }

    public static PriorTable parse(byte[] file) {
        ByteBuffer b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
        if (file.length < 40 || b.get(0) != 'N' || b.get(1) != 'A' || b.get(2) != 'P' || b.get(3) != 'R') {
            throw new IllegalArgumentException("출현 확률표 형식이 아니다");
        }
        b.position(4);
        int version = b.getInt();
        if (version != 1) throw new IllegalArgumentException("지원하지 않는 확률표 버전 " + version);
        int rows = b.getInt();
        int cols = b.getInt();
        int months = b.getInt();
        int n = b.getInt();
        float lat0 = b.getFloat();
        float lon0 = b.getFloat();
        float deg = b.getFloat();
        float step = b.getFloat();
        int cells = rows * cols;
        byte[] has = new byte[cells * months];
        b.get(has);
        int pos = b.position();
        pos += (4 - (pos % 4)) % 4;
        long need = (long) cells * months * n;
        if (file.length - pos != need) {
            throw new IllegalArgumentException("확률표 길이 불일치: " + (file.length - pos) + " != " + need);
        }
        return new PriorTable(rows, cols, months, n, lat0, lon0, deg, step, has, file, pos);
    }

    /** 위경도 → 격자 칸 번호. 격자 밖이면 -1. */
    public int cellIndex(double lat, double lon) {
        if (Double.isNaN(lat) || Double.isNaN(lon)) return -1;
        int ry = (int) Math.floor((lat - lat0) / gridDeg);
        int cx = (int) Math.floor((lon - lon0) / gridDeg);
        if (ry < 0 || ry >= rows || cx < 0 || cx >= cols) return -1;
        return ry * cols + cx;
    }

    /** month1 은 1~12. 이 칸·월에 원래 관찰 기록이 있었는가. 없으면 보정하지 않는다. */
    public boolean hasData(int cell, int month1) {
        if (cell < 0 || cell >= rows * cols || month1 < 1 || month1 > months) return false;
        return hasData[cell * months + (month1 - 1)] != 0;
    }

    public double logP(int cell, int month1, int row) {
        int idx = qOffset + ((cell * months) + (month1 - 1)) * n + row;
        return -(q[idx] & 0xff) * (double) step;
    }
}
