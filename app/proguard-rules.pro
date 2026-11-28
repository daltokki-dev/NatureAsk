# ─────────────────────────────────────────────────────────────────────────────
#  NatureAsk R8 규칙
# ─────────────────────────────────────────────────────────────────────────────
#  Luna Talk v5→v6 교훈: 디버그 빌드에서는 멀쩡하고 release 에서만 죽는 문제는
#  모두 R8 이 이름으로 찾는 클래스·생성자를 지워서 생겼다. release 빌드
#  (내부 앱 공유)로 반드시 판별 1회를 해 볼 것.

# 1) ONNX Runtime. 네이티브 코드가 자바 클래스·필드·메서드를 이름으로 찾는다
#    (OrtSession, OnnxTensor, OrtException 생성자 등). 패키지 전체를 고정한다.
-keep class ai.onnxruntime.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# 2) 크래시 리포트(Play vitals)의 자바 스택에 줄 번호가 남게 한다.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 3) androidx.startup 이 매니페스트에 적힌 Initializer 를 이름으로 만들 때 쓰는 생성자.
#    (Luna Talk v6 핫픽스와 같은 이유. 지금은 직접 쓰지 않지만 라이브러리가 쓸 수 있다)
-keep class * implements androidx.startup.Initializer {
    public <init>();
}
