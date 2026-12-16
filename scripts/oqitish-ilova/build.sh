#!/usr/bin/env bash
# Haydovchi Android ilovasi — oʻqitish skrinshotlari (OQ-4). Production’ga ulanmaydi: API mock, namuna maʼlumot.
# Natija: docs/oqitish/manba/ilova/*.jpg (390×844, ×2). Ishlatish: bash scripts/oqitish-ilova/build.sh
set -euo pipefail
R=$(cd "$(dirname "$0")/../.." && pwd)
W=$(mktemp -d)
tar -C "$R/mobile" --exclude node_modules -cf - . | tar -C "$W" -xf -
cd "$W"
npm ci --no-audit --no-fund >/dev/null
# Faqat vaqtinchalik nusxada: veb uchun react-dom/react-native-web va SecureStore → localStorage shim
EXPO_OFFLINE=1 npx expo install react-native-web @expo/metro-runtime >/dev/null
npm i "react-dom@$(node -p 'require("react/package.json").version')" --no-audit --no-fund >/dev/null
cat > node_modules/expo-secure-store/build/ExpoSecureStore.web.js <<'JS'
const ls = () => globalThis.localStorage;
export default {
  isAvailableAsync: async () => true,
  getValueWithKeyAsync: async (k) => ls().getItem(k),
  setValueWithKeyAsync: async (v, k) => { ls().setItem(k, v); },
  deleteValueWithKeyAsync: async (k) => { ls().removeItem(k); },
  getValueWithKeySync: (k) => ls().getItem(k),
  setValueWithKeySync: (v, k) => { ls().setItem(k, v); },
  canUseBiometricAuthentication: () => false,
};
JS
EXPO_OFFLINE=1 EXPO_PUBLIC_API_URL=http://mock.local npx expo export --platform web --output-dir dist >/dev/null
NODE_PATH=$(npm root -g) FLOW="$R/scripts/oqitish-ilova/flow.cjs" node "$R/scripts/oqitish-ilova/shot-mobile.cjs" "$W/dist" "$W/png"
python3 - "$W/png" "$R/docs/oqitish/manba/ilova" <<'PY'
import sys, glob, os
from PIL import Image
os.makedirs(sys.argv[2], exist_ok=True)
for f in sorted(glob.glob(sys.argv[1] + "/*.png")):
    Image.open(f).convert("RGB").save(os.path.join(sys.argv[2], os.path.basename(f)[:-4] + ".jpg"), quality=85)
PY
rm -rf "$W"
