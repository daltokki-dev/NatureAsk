package aromisoft.android.product.speciesid.ui;

import android.content.Context;

import org.json.JSONObject;

import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.data.DexEntry;
import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.PairAnswer;
import aromisoft.android.product.speciesid.engine.Species;
import aromisoft.android.product.speciesid.engine.TaxonNames;
import aromisoft.android.product.speciesid.pack.Pack;

/** v08 결과 화면·도감 목록이 함께 쓰는 이름 문구(두 후보 답, 사용자 정답). */
final class AnswerText {
    private AnswerText() {}

    /** 저장 당시와 같은 팩이 설치돼 있으면 그 판별기, 아니면 null(행 번호가 다를 수 있다). */
    static Identifier identifierFor(DexEntry e) {
        Pack pack = NatureAskApp.get().pack();
        boolean same = pack != null && pack.manifest.packId.equals(e.packId)
                && pack.manifest.version.equals(e.packVersion);
        return same ? pack.identifier : null;
    }

    static String speciesName(Species s, String lang) {
        return TaxonNames.species(s, lang).primary;
    }

    /** "A 또는 B". */
    static String pairTitle(Context c, Identifier id, int[] pair, String lang) {
        return c.getString(R.string.pair_title, speciesName(id.species(pair[0]), lang),
                speciesName(id.species(pair[1]), lang));
    }

    /** 저장된 결과가 두 후보 답이면 {1위, 2위} 행, 아니면 null. */
    static int[] pairOf(DexEntry e, Identifier id) {
        if (id == null || e.resultJson == null) return null;
        try {
            return PairAnswer.of(IdResult.fromJson(new JSONObject(e.resultJson)), id.config());
        } catch (Exception ex) {
            return null;
        }
    }

    /** 사용자가 알려 준 정답의 이름. 정답이 없으면(없음·모름) null. */
    static String userAnswerName(DexEntry e, Identifier id, String lang) {
        if (!e.hasUserAnswer()) return null;
        if (DexEntry.PICK_TEXT.equals(e.userPickSource)) return e.userPickText;
        if (DexEntry.PICK_CONFIRM.equals(e.userPickSource)) {
            String common = aromisoft.android.product.speciesid.engine.TaxonNames.firstName("ko".equals(lang) ? e.nameKo : e.nameEn);
            return common != null ? common : e.scientific;
        }
        if (id != null && e.userPickRow != null && e.userPickRow >= 0 && e.userPickRow < id.speciesCount()) {
            return speciesName(id.species(e.userPickRow), lang);
        }
        // v10 질문 답(PICK_COMMUNITY)이 목록 밖 이름·속·과면 학명 없이 글자만 있다.
        return e.userPickSci != null ? e.userPickSci : e.userPickText;
    }

    /** 결과 화면의 '내가 고른 답' 문구. 기록이 없으면 null. */
    static String userAnswerLine(Context c, DexEntry e, Identifier id, String lang) {
        if (e.userPickSource == null) return null;
        switch (e.userPickSource) {
            case DexEntry.PICK_CONFIRM:
                return c.getString(R.string.user_answer_confirm);
            case DexEntry.PICK_NONE:
                return c.getString(R.string.user_answer_none);
            case DexEntry.PICK_TEXT:
                return c.getString(R.string.user_answer_text, e.userPickText);
            default: {
                String n = userAnswerName(e, id, lang);
                return n == null ? null : c.getString(R.string.user_answer, n);
            }
        }
    }
}
