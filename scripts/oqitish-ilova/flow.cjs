module.exports = async ({ page, go, shot, setState }) => {
  const click = async (t, opts = {}) => { const l = page.getByText(t, { exact: true }); await (opts.last ? l.last() : l.nth(opts.nth ?? 0)).click(); await page.waitForTimeout(500); };
  // PIN oʻrnatish → PIN kirish
  for (const k of ["1","2","3","4"]) await click(k);
  await page.waitForTimeout(600);
  for (const k of ["1","2","3","4"]) await click(k);
  await page.waitForTimeout(800);
  await go("/pin", "transit"); await shot("03-pin");
  await go("/load", "planned"); await shot("04-yuklash");
  await go("/load", "loadedPart"); await click("Farq bor"); await page.locator("input").nth(0).fill("4"); await page.locator("input").nth(1).fill("1 quti topilmadi"); await shot("05-yuklash-farq");
  await go("/load", "loadedAll"); await shot("06-yuklash-tayyor");
  await go("/home", "transit"); await shot("07-reys");
  await go("/stop/101", "transit"); await shot("08-manzil");
  await go("/stop/101", "transitPhoto"); await shot("09-manzil-tayyor");
  await click("Qisman"); await page.locator("input").first().fill("1000000"); await page.waitForTimeout(300); await shot("10-tolov-qisman");
  await go("/stop/101", "transit"); await click("Mijoz imzosi"); { const box = await page.getByText("Mijoz barmogʻi bilan imzo qoʻysin.").boundingBox(); const y0 = box.y + 90; await page.mouse.move(80, y0 + 60); await page.mouse.down(); for (let i = 0; i <= 40; i++) await page.mouse.move(80 + i * 6, y0 + 60 + Math.sin(i / 3) * 30, { steps: 2 }); await page.mouse.up(); await page.mouse.move(120, y0 + 110); await page.mouse.down(); await page.mouse.move(300, y0 + 100, { steps: 10 }); await page.mouse.up(); } await shot("11-imzo");
  await go("/stop/101", "transitPhoto"); await click("Qisman", { nth: 1 }); await page.locator("input").nth(2).fill("2"); await page.waitForTimeout(300); await shot("12-qisman");
  await click("Yetkazilmadi", { last: true }); await shot("13-yetkazilmadi");
  await go("/home", "transit2"); await shot("14-reys-davomi");
  await go("/home", "allDone"); await shot("15-reys-yakunlash");
  await go("/home", "returnWait"); await shot("16-reys-xulosa");
  await go("/expenses?trip=77", "transit"); await shot("17-yol-xarajatlari");
  await go("/expense-new", "transit"); await click("Yoqilgʻi"); await page.locator("input").first().fill("300000"); await page.locator("input").nth(1).fill("25"); await page.locator("input").nth(2).fill("12000"); await shot("18-xarajat-yangi");
  await go("/spend", "transit"); await shot("19-xarajatlarim");
  await go("/chat"); await shot("20-chat");
  await go("/chat/31"); await shot("21-chat-yozishma");
  await go("/history"); await shot("22-tarix");
  await go("/profile"); await shot("23-profil");
};
