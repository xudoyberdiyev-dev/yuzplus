import type { MetadataRoute } from "next";

/** EQ6 (egasi 30.11): dastur (app.100plus.uz) qidiruv tizimlarida indekslanmaydi. Landing (100plus.uz) — alohida loyiha. */
export default function robots(): MetadataRoute.Robots {
  return { rules: { userAgent: "*", disallow: "/" } };
}
