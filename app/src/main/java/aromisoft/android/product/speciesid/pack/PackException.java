package aromisoft.android.product.speciesid.pack;

/** 팩을 쓸 수 없을 때. 메시지는 로그·평가 보고서용이다(화면에는 정해진 문구를 쓴다). */
public class PackException extends Exception {
    public PackException(String message) {
        super(message);
    }

    public PackException(String message, Throwable cause) {
        super(message, cause);
    }
}
