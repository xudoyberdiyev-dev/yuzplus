import { useMutation } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import { ApiError } from "@/lib/api/errors";

export interface ProblemInput {
  image: Blob;
  page: string;
  comment: string;
  screen: string;
}

/** TK-14: POST /api/feedback/problem (multipart). Xodim/filial/kompaniya — serverda sessiyadan. */
export function useSubmitProblem() {
  return useMutation({
    mutationFn: async (v: ProblemInput) => {
      await ensureCsrf();
      return unwrap(
        api.POST("/api/feedback/problem", {
          body: { file: v.image as unknown as string },
          bodySerializer: () => {
            const fd = new FormData();
            fd.append("file", v.image, "ekran.jpg");
            fd.append("page", v.page);
            if (v.comment.trim()) fd.append("comment", v.comment.trim());
            fd.append("screen", v.screen);
            return fd;
          },
        }),
      );
    },
  });
}

/** 429 (daqiqalik yoki kunlik cheklov) — serverning tushunarli matni alohida sarlavha bilan koʻrsatiladi. */
export function isLimitError(e: unknown): e is ApiError {
  return e instanceof ApiError && e.status === 429;
}
