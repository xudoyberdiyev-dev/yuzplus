import type { components } from "@/lib/api/schema";

export type QuestionStat = components["schemas"]["AssistantQuestionStat"];

/** Egasi sahifasi: serverdagi `GET /api/assistant/questions` ruxsati bilan bir xil. */
export const QUESTIONS_PERM = "settings.edit";
export const QUESTIONS_KEY = ["assistant", "questions"] as const;

export const PERIODS = ["7", "30", "90"] as const;
export type Period = (typeof PERIODS)[number];
export const VIEWS = ["ALL", "UNANSWERED", "NOT_HELPFUL"] as const;
export type View = (typeof VIEWS)[number];

export function parsePeriod(v: string | null): Period {
  return (PERIODS as readonly string[]).includes(v ?? "") ? (v as Period) : "30";
}

export function parseView(v: string | null): View {
  return (VIEWS as readonly string[]).includes(v ?? "") ? (v as View) : "ALL";
}

/** Koʻrinish va qidiruv boʻyicha filtr (katta-kichik harfsiz, tutuq belgilarsiz); server tartibi saqlanadi. */
export function filterQuestions(rows: readonly QuestionStat[], view: View, search: string): QuestionStat[] {
  const norm = (s: string) => s.toLocaleLowerCase().replace(/[ʻʼ'`‘’]/g, "");
  const q = norm(search.trim());
  return rows.filter(
    (r) => (view === "ALL" || (view === "UNANSWERED" ? r.unanswered > 0 : r.notHelpful > 0)) && (q === "" || norm(r.question).includes(q)),
  );
}

/** Yorliqlardagi sonlar (savol guruhlari soni). */
export function viewCounts(rows: readonly QuestionStat[]): Record<View, number> {
  return {
    ALL: rows.length,
    UNANSWERED: rows.filter((r) => r.unanswered > 0).length,
    NOT_HELPFUL: rows.filter((r) => r.notHelpful > 0).length,
  };
}
