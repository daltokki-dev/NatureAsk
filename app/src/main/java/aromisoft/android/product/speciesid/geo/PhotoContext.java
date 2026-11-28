package aromisoft.android.product.speciesid.geo;

import android.content.ContentResolver;
import android.net.Uri;

import androidx.exifinterface.media.ExifInterface;

import java.io.InputStream;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * 사진의 촬영 월과 위치(인수인계서 5장 1단계).
 *
 * 위치는 격자 칸 번호를 구하는 데만 쓰고 어디에도 저장하지 않는다. 이 객체도 판별이 끝나면 버린다.
 * 갤러리 사진은 Android 사진 선택기가 GPS 를 지우는 경우가 많다. 그 경우 촬영일이 24시간 이내면
 * 현재 위치를 대신 쓴다(방금 찍은 사진일 가능성이 높다). 그보다 오래된 사진은 위치 없이 판별한다.
 */
public final class PhotoContext {
    public final double lat;     // NaN = 모름
    public final double lon;
    public final int month;      // 1~12, 0 = 모름
    public final String locationSource;  // exif / device / none

    public PhotoContext(double lat, double lon, int month, String locationSource) {
        this.lat = lat;
        this.lon = lon;
        this.month = month;
        this.locationSource = locationSource;
    }

    public boolean hasLocation() {
        return !Double.isNaN(lat) && !Double.isNaN(lon);
    }

    /** 카메라로 방금 찍은 사진: 지금 위치와 이번 달. */
    public static PhotoContext forCamera(double[] deviceLatLon) {
        int m = Calendar.getInstance().get(Calendar.MONTH) + 1;
        if (deviceLatLon != null) return new PhotoContext(deviceLatLon[0], deviceLatLon[1], m, "device");
        return new PhotoContext(Double.NaN, Double.NaN, m, "none");
    }

    /** 갤러리 사진: EXIF 의 촬영일·GPS. */
    public static PhotoContext forGallery(ContentResolver cr, Uri uri, double[] deviceLatLon) {
        Date taken = null;
        double[] gps = null;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in != null) {
                ExifInterface ex = new ExifInterface(in);
                // 대회판: 사진의 GPS 는 읽지 않는다(위치를 쓰지 않는다).
                String dt = ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
                if (dt == null) dt = ex.getAttribute(ExifInterface.TAG_DATETIME);
                if (dt != null) {
                    try {
                        taken = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(dt);
                    } catch (ParseException ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        int month = 0;
        if (taken != null) {
            Calendar c = Calendar.getInstance();
            c.setTime(taken);
            month = c.get(Calendar.MONTH) + 1;
        }
        if (gps != null && !(gps[0] == 0 && gps[1] == 0)) {
            return new PhotoContext(gps[0], gps[1], month, "exif");
        }
        boolean recent = taken != null
                && Math.abs(System.currentTimeMillis() - taken.getTime()) < 24L * 3600 * 1000;
        if (recent && deviceLatLon != null) {
            return new PhotoContext(deviceLatLon[0], deviceLatLon[1], month, "device");
        }
        return new PhotoContext(Double.NaN, Double.NaN, month, "none");
    }
}
