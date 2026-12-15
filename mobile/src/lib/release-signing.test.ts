import { test } from "node:test";
import assert from "node:assert/strict";
import { createRequire } from "node:module";

// V1Y-7: release imzo plagini — Expo shablonidagi build.gradle ga toʻgʻri qoʻshilishini tekshiradi.
const require = createRequire(import.meta.url);
const { applySigning } = require("../../plugins/with-release-signing.js") as {
  applySigning: (gradle: string) => string;
};

const TEMPLATE = `android {
    signingConfigs {
        debug {
            storeFile file('debug.keystore')
            storePassword 'android'
            keyAlias 'androiddebugkey'
            keyPassword 'android'
        }
    }
    buildTypes {
        debug {
            signingConfig signingConfigs.debug
        }
        release {
            signingConfig signingConfigs.debug
            minifyEnabled enableProguardInReleaseBuilds
        }
    }
}
`;

test("release kalit konfiguratsiyasi env orqali qoʻshiladi", () => {
  const out = applySigning(TEMPLATE);
  assert.match(out, /if \(System\.getenv\("YUZPLUS_KEYSTORE"\)\) \{\n\s+release \{/);
  for (const env of ["YUZPLUS_KEYSTORE_PASSWORD", "YUZPLUS_KEY_ALIAS", "YUZPLUS_KEY_PASSWORD"]) {
    assert.ok(out.includes(`System.getenv("${env}")`), env);
  }
});

test("faqat release build turi almashtiriladi, debug oʻzgarmaydi", () => {
  const out = applySigning(TEMPLATE);
  const debugBlock = out.slice(out.indexOf("buildTypes"), out.indexOf("release {", out.indexOf("buildTypes")));
  assert.ok(debugBlock.includes("signingConfig signingConfigs.debug"));
  assert.ok(
    out.includes(
      'signingConfig System.getenv("YUZPLUS_KEYSTORE") ? signingConfigs.release : signingConfigs.debug',
    ),
  );
  // kalit yoʻq boʻlsa — debug (hozirgidek)
  assert.equal(out.match(/signingConfigs\.release/g)?.length, 1);
});

test("ikki marta qoʻllash — oʻzgarishsiz (prebuild qayta ishga tushsa)", () => {
  const once = applySigning(TEMPLATE);
  assert.equal(applySigning(once), once);
});

test("kutilmagan build.gradle — aniq xato", () => {
  assert.throws(() => applySigning("android {}\n"), /tuzilmasi kutilganidek emas/);
});
