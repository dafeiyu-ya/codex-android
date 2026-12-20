"""Post-build settings surface checks. Not a device rendering or interaction test."""
import re,sys,zipfile
from pathlib import Path
pkg=Path('android/java/ai/codexia'); root=pkg/'ui/settings'
classes=Path('out/work/classes/ai/codexia')
nav=(root/'NativeSettingsOverlay.java').read_text()
items=set(re.findall(r'new CatSpec\("(\w+)"',nav))
assert items==set(re.findall(r'registerPaneFactory\("(\w+)"',nav))==set('general provider codex run storage device update usage trouble'.split())
assert 'SETTINGS_MODAL_W_DP' not in nav and 'GOLDEN_RATIO' not in nav
assert all(x in nav for x in ('pages.push(p)','pages.pop()','pages.peek().navigateBack()','this::onBackPressed','paneHostView.addView(p.view','wideMode||activeCat==null'))
controller=(pkg/'ProviderKeyCard.java').read_text()
assert 'page.interceptBack(' in controller and 'page.setOnClose(' in controller
assert 'setSaveEnabled(false)' in controller and 'setImportantForAutofill' in controller
assert 'filterableList(' in controller and 'ProviderDiscovery.read(' in controller
assert 'DeviceAccess.settings(' in (root/'DeviceSettingsPane.java').read_text()
assert 'p0Shell.confirmTools(' in (pkg/'MainActivity.java').read_text()
assert 'CodexAccount.open(' in controller and 'CodexAccount.open(' not in (root/'TroubleSettingsPane.java').read_text()
files=list((classes/'ui/settings').glob('*.class'))+list(classes.glob('ProviderKeyCard*.class'))+list(classes.glob('CodexAccount*.class'))
assert len(files)>25
for f in files:
 data=f.read_bytes()
 for name in ['android/app/AlertDialog','android/app/Dialog','android/widget/PopupWindow','FormControlsKit$GoldenDialog','android/widget/Toast','NativeDetailDialogs','BottomSheetDialog']:
  assert name.encode() not in data,(f,name)
with zipfile.ZipFile(sys.argv[1]) as apk:
 dex=b''.join(apk.read(p) for p in apk.namelist() if p.endswith('.dex'))
 for name in ['SettingsPage','SettingsLayout','GeneralSettingsPages','NativeSettingsOverlay']:
  assert ('Lai/codexia/ui/settings/'+name+';').encode() in dex,name
 for old in ('GeneralDialogsHelper','CliVersionsDialog','ProviderSettingsPane$PickerButton'):
  assert ('Lai/codexia/ui/settings/'+old+';').encode() not in dex,old
print('PASS settings: 9 registered categories; page routes and back stack present;',len(files),'compiled settings/account classes without direct popup, dialog or Toast references; APK contains new page classes')
# Browser sign-in must not reintroduce developer-only flows in the Android client.
for retired in ('SampleRead','LocalDnsTunnel','Items'):
 assert not (classes/(retired+'.class')).exists(),retired
 assert ('Lai/codexia/'+retired+';').encode() not in dex
for marker in (b'chatgptDeviceCode',b'pocket_read_sample',b'auth.openai.com/codex/device',b'code-mode-check',b'POCKET_RO'):
 assert marker not in dex,marker
account=(pkg/'CodexAccount.java').read_text();server=(pkg/'Session.java').read_text()
assert 'openBrowser()' in account and 'status' in account and not any(v in account for v in ('diagnostics','copyText(','GatewayService','DNS','设备码','testResult'))
assert 'obj("type","chatgpt")' in server and 'Wire.validBrowserLogin' in server
assert 'rpc("thread/start"' not in server and 'rpc(resume?"thread/resume":"thread/start"' in server
run=(root/'RunSettingsPane.java').read_text()
assert 'system.setText(NativeTheme.t("系统设置"))' in run and 'SettingsCoreClient.openAppSettings(app)' in run
print('PASS browser-only subscription UI, no demo tool or DNS tunnel in client DEX, named system settings action')
