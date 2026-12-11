# Banana Native for the Galaxy Z Flip5

This fork of [Banana Native](README.md) is tuned for the **Samsung Galaxy Z Flip5** (SM-F731\*) running Mesa **Turnip**.
Upstream source: `https://git.eden-emu.dev/Wick3dPhant0m/BananaNative`, branch `android`, commit `149f72c6`.

> 한국어 안내가 먼저 나오고, 영어 요약이 아래에 있습니다.

## 무엇이 다른가

Z Flip5는 이 프로젝트가 테스트한 폰(Snapdragon 8 Elite 급, RAM 12–16 GB)과 다릅니다.

| 항목 | Z Flip5 | 문제 |
|---|---|---|
| GPU | Adreno 740 @ 719 MHz | Adreno 840의 약 절반 |
| RAM | 8 GB (안드로이드 표시 약 7.3 GiB) | 원본 README는 12 GB 이상을 요구; 메모리 부족 시 안드로이드가 게임을 강제 종료 |
| 발열 | 작은 폴더블 바디 | 무거운 게임에서 몇 분 안에 스로틀링, 프레임이 20–40 fps 사이를 오르내림 |
| 화면 | 6.7" 2640x1080 120 Hz | 1080p 렌더링은 GPU 부담이 큼 |

그래서 이 빌드는 **화면 해상도(1080p)를 유지하면서 프레임을 최대한 끌어올리도록** **기본값**만 바꿉니다. 직접 고른 설정이 항상 우선합니다.

| 설정 | 원본 기본값 | Z Flip5 기본값 | 이유 |
|---|---|---|---|
| 게임 해상도 | Phone 1080p | **Phone 1080p (고정)** | Z Flip5 화면의 세로 1080줄과 같아 화면이 보여 줄 수 있는 가장 선명한 해상도입니다. 1440p 이상은 화면이 표시하지 못하는 픽셀까지 그려 프레임만 깎습니다. 동적 해상도를 지원하는 게임은 무거운 장면에서만 잠시 낮췄다가(기본 40–100%) 다시 1080p로 돌아옵니다 |
| GPU 클럭 유지 (Keep GPU clock up) | 꺼짐 | **켜짐** | Turnip에서는 GPU를 최고 클럭(719 MHz)으로 고정합니다. 메뉴·로딩 뒤에 클럭이 낮게 머물러 20 fps에 갇히는 현상을 막습니다. 대신 더 뜨거워집니다 |
| 프레임 생성 (Frame generation) | 꺼짐 | **켜짐, 목표 120 fps** (Lossless.dll을 넣었을 때만) | 게임 프레임 사이에 프레임을 만들어 30/60 fps 게임을 화면에 최대 120 fps로 보여 줍니다. 입력 지연이 조금 늘고 UI가 약간 일렁일 수 있습니다 |
| GPU 드라이버 | System (퀄컴) | **설치된 Turnip 중 가장 최근 것** | 설정 › GPU 드라이버를 한 번도 바꾸지 않은 경우만 적용. System을 직접 고르면 System 유지 |
| RAM 세이버 | 꺼짐 | **켜짐 (RAM 8 GB 이하)**, 메모리 부족으로 한 번 꺼진 게임은 **Strong** | 텍스처 풀을 압축 RAM 대신 저장소 파일에 둬서 메모리 부족 종료를 막습니다. 저장 공간이 몇 GB 필요. 그래도 안드로이드가 메모리 부족으로 게임을 끄면, 그 게임은 다음 실행부터 자동으로 Strong이 됩니다 (아래 "저절로 꺼질 때") |
| 발열 캡 | (안드로이드에서는 없음) | **thermal status "severe"부터만 30 fps 고정** | 시스템이 허락하는 한 프레임을 유지하고, 심하게 뜨거울 때만 일정한 30 fps로 잡아 폰을 식힙니다. 30초 동안 식으면 원래대로 복귀 |
| 텍스처 캐시 | 60프레임마다 한도 측정 | **매초 측정, 메모리 부족 중에는 한도를 올리지 않음** (8 GB 이하) | 큰 장면 전환 때 메모리 급증으로 종료되는 것을 막습니다 |
| 시스템 게임 개입 | 허용 | **다운스케일·FPS 강제 끔** | 해상도와 프레임은 앱이 직접 관리합니다 (모든 기기) |
| 로딩 힌트 | 없음 | **첫 프레임까지 "loading" 상태** | 안드로이드가 로딩 중 CPU 클럭을 올릴 수 있습니다 (모든 기기) |

우선순위는 다음과 같습니다: 게임별 설정 → 이 폰용 추천값(게임 프로필) → 설정 화면 → **Z Flip5 기본값** → 원본 기본값. `env.txt`와 게임별 Extra environment 줄도 항상 우선합니다.

### 발열 캡은 언제 동작하나

- 프레임 스텝이 있는 게임(호스트가 vsync 단위로 진행을 제어하는 게임)과, 측정한 프레임레이트에 맞춰 게임 속도가 따라가는 게임(`fps_decouple`)에서만 30 fps로 잡습니다. 프레임 수로 시간을 세는 게임은 느려지기 때문에 건드리지 않습니다.
- 로그 줄: `[nvn] thermal state 2: the frame step ... holds 30 fps` (호스트 내부 단계 2 = 안드로이드 severe) 그리고 `main: frame limit ... held at 30 fps while the phone is hot`.
- 끄기: `env.txt` 또는 게임의 Extra environment에 `DM_THERMAL_CAP=0`.
- 시점 바꾸기: `DM_THERMAL_CAP_AT=2` (moderate, 더 일찍 잡아 프레임이 덜 흔들림), `=4` (critical, 더 늦게).

### 프레임 생성 켜기

프레임 생성은 Lossless Scaling(Steam 유료 앱)의 `Lossless.dll`이 필요합니다. 앱에 포함할 수 없으므로 직접 넣어야 합니다: 설정 › **Frame generation** › DLL 선택. 넣고 나면 이 빌드는 자동으로 켜고 목표를 120 fps로 둡니다. 게임 자체 프레임이 30 fps 아래로 떨어지면 생성이 멈춥니다(`DM_LSFG_MIN_FPS`).

## 설치

1. GitHub Actions의 **Build Z Flip5 APK** 워크플로가 만든 `nxnative-android-zflip5.apk`를 받습니다 (Actions → 실행 기록 → Artifacts, 또는 태그를 붙였다면 Releases).
2. 앱 이름은 **Banana Native zflip5**, 패키지는 `dev.nxnative.android.zflip5`입니다. 공식 앱과 **따로 설치**되므로 공식 앱의 세이브는 건드리지 않습니다. 이 앱의 파일은 `/sdcard/Android/data/dev.nxnative.android.zflip5/files/`에 있습니다.
3. 처음 실행하면 **모든 파일 접근** 권한을 허용합니다.
4. 디버그 키로 서명된 빌드입니다. 설치할 때 "알 수 없는 앱" 설치 허용이 필요합니다.

### "앱이 설치되지 않았습니다"가 뜰 때

저장소에 고정 서명 키(Secret `NX_DEBUG_KEYSTORE`, 아래 [직접 빌드](#직접-빌드))가 없으면 빌드마다 서명 키가 새로 만들어집니다. Android는 서명 키가 다른 APK로 기존 앱을 업데이트하지 않으므로, 이전 빌드가 설치된 휴대폰에서는 이 메시지가 뜹니다. 릴리스 설명에 "Signed with a new debug key"라고 적혀 있으면 이 경우입니다.

1. 게임마다 게임 페이지 › **세이브 백업**을 합니다. 백업은 앱을 지워도 남는 공용 저장소나, 고른 위치의 `.zip`에 저장됩니다.
2. 기존 **Banana Native zflip5** 앱을 삭제합니다. 앱 안의 팩, 가져온 키와 펌웨어, 설치한 GPU 드라이버도 함께 지워집니다. 앱 밖에 둔 게임 파일(덤프 폴더, `.nup`)과 `Lossless.dll`은 남지만, 게임 추가에서 **앱 안으로 복사한** 덤프는 함께 지워집니다.
3. 새 APK를 설치한 뒤 게임 추가, 키와 펌웨어, Turnip을 다시 하고 **준비**를 다시 합니다. 세이브는 게임 페이지 › **세이브 복원** 또는 **세이브 가져오기**로 되돌립니다.

APK 파일 크기(약 800 MB)의 두 배쯤 여유 공간이 필요합니다. 공간이 모자라거나 받다가 끊긴 파일도 같은 메시지를 냅니다. 받은 파일의 SHA-256은 릴리스 설명의 값과 같아야 합니다.

### Turnip 드라이버 설치

설정 › **GPU driver** › **Install…** › **Download…**를 누른 뒤 Adreno 7xx(a7xx)용 Turnip을 고릅니다.

- **Mr. Purple Turnip** (`MrPurple666/purple-turnip`): 프로젝트 기록상 Adreno 740 핸드헬드(AYN Thor, Odin 2)에서 잘 돌았던 T30 계열입니다.
- **KIMCHI Turnip** (`K11MCH1/AdrenoToolsDrivers`) 또는 **whitebelyash Turnip CI**도 됩니다.
- 설치가 끝나면 이 빌드는 설정을 건드리지 않아도 가장 최근에 설치한 Turnip을 기본으로 씁니다. 실행 로그의 `[vk] driver: ... driver ID 18` 줄로 확인할 수 있습니다 (18 = MESA_TURNIP).
- Adreno 740에서 UBWC 힌트를 시스템 드라이버와 맞추는 처리는 원본에 이미 있습니다 (`DM_VK_TU_UBWC_HINT`).

## One UI 권장 설정

- **화면 모션 부드러움 → 적응형** (120 Hz): 앱이 게임 프레임레이트에 맞춰 창의 프레임레이트를 요청합니다.
- **RAM Plus 켜기** (설정 › 디바이스 케어 › 메모리): 8 GB 폰에서 메모리 여유를 늘려 강제 종료를 줄입니다.
- **절전 모드 끄기**, 그리고 게임 중에는 다른 무거운 앱을 닫기.
- **케이스 벗기기, 쿨러 사용**: 플립 바디는 열이 빨리 찹니다. 발열 캡이 걸리는 시점을 크게 늦춥니다.
- 첫 실행이나 드라이버를 바꾼 직후에는 셰이더/파이프라인 캐시가 쌓일 때까지 끊김이 있습니다. 두 번째 실행부터 부드러워집니다.

## 현실적인 기대치

- **Switch 2 타이틀**(타이틀 ID가 `04`로 시작)은 원본 기준으로도 RAM 12 GB(마리오 카트 월드는 16 GB)가 필요합니다. 8 GB에서는 RAM 세이버를 켜도 안드로이드가 종료시킬 수 있습니다 (아래 "저절로 꺼질 때").
- **Switch 1 타이틀**(`01`로 시작하는 실험용 프로필)은 메모리 요구량이 작아 Z Flip5에 더 잘 맞습니다.
- 이 튜닝은 실제 Z Flip5에서 프레임을 측정한 결과가 아닙니다. 하드웨어 사양과 프로젝트의 Adreno 740 측정 기록을 바탕으로 정한 기본값입니다. 오버레이(FPS, 온도, RAM)를 켜고 직접 확인하고, 필요하면 설정에서 바꾸세요.

## 저절로 꺼질 때 (메모리 부족 종료)

로그 끝에 오류 줄 없이 게임이 꺼지면 대부분 안드로이드의 메모리 부족 종료(lmkd)입니다. 예를 들어 공식 앱 0.3.55에서 젤다 시간의 오카리나는 인트로 영상 다음 첫 3D 장면에서 꺼졌습니다. 그때 RAM 세이버는 꺼져 있었습니다. 로그를 보면 게임 메모리 1.7 GB가 압축 RAM(zram)에 있었고, 그 순간 게임이 290 MB짜리 12288x12288 그림자 맵을 새로 만들었습니다.

- 이 빌드는 RAM 8 GB 이하에서 RAM 세이버를 기본으로 켭니다. 그래서 게임의 텍스처 풀이 zram 대신 저장소 파일로 갑니다.
- 그래도 꺼지면 런처가 "게임이 예기치 않게 종료됨" 창에서 이유를 알려 주고, 그 게임만 **RAM 절약: 강함(Strong)**으로 올립니다. 다음 실행부터 적용되고, 큰 텍스처의 가장 세밀한 두 단계를 빼서 메모리를 더 아낍니다. 가까이서 보면 텍스처가 조금 흐려집니다.
- 게임 설정에서 RAM 절약을 직접 켜거나 끄면 그 선택이 항상 우선합니다.
- 함께 하면 좋은 것: One UI의 **RAM Plus** 켜기, 게임 전에 다른 앱 닫기, 저장 공간 몇 GB 확보.
- 다시 꺼지면 그 창의 **Share log**로 로그를 보내 주세요. 로그 시작 부분의 `RAM saver: level ...` 줄에 적용된 단계가 나옵니다.

## 3DS 게임: Banana 3DS와 두 번째 화면 (S6)

3DS 게임은 별도 앱 **Banana 3DS**에서 실행합니다. Azahar 3DS 에뮬레이터에 USB 두 번째 화면 기능을 넣은 버전입니다. 홈 화면의 3DS 버튼(두 화면 모양)을 누르면 이 앱이 열립니다. 설치돼 있지 않으면 설치 안내가 나옵니다. 게임은 본인 3DS에서 덤프한 것을 Azahar와 같은 방식으로 추가합니다.

| 기기 | 설치할 파일 | 하는 일 |
|---|---|---|
| Z Flip5 | `banana-3ds.apk` | 게임 실행, 상단 화면 |
| Galaxy Tab S6 같은 두 번째 기기 (Android 7 이상) | `banana-screen.apk` (바나나 스크린) | 하단 화면 + 터치스크린 |

두 파일은 Releases의 `azahar-build-*` 릴리스에 함께 올라갑니다.

1. 두 기기를 USB-C 데이터 케이블로 연결합니다. 한쪽 기기에서 "Banana 3DS(또는 바나나 스크린)로 열까요?"라고 물으면 **항상**에 체크하고 허용하세요. 상대 기기가 액세서리 모드로 바뀐 뒤 한 번 더 물을 수 있습니다.
2. Banana 3DS에서 게임을 시작합니다. 1~2초 안에 하단 화면이 S6로 넘어가 4:3 비율로 화면 높이를 꽉 채웁니다. 플립5에는 상단 화면만 남습니다. 듀얼 스크린 게임기처럼 S6를 터치하면 3DS 터치스크린으로 동작합니다.
3. 케이블을 뽑거나 S6에서 바나나 스크린을 나가면, 두 화면이 다시 플립5에 원래 레이아웃으로 돌아옵니다.

- 어느 기기가 USB 호스트가 되든 동작합니다. 호스트가 상대 기기에 전원을 주므로, 태블릿이 호스트면 플립5가 충전됩니다. 바꾸려면 아무 기기에서나 USB 알림의 "USB 제어 기기"를 바꾸세요.
- 반응이 없으면 S6에서 바나나 스크린을 직접 열거나 게임을 다시 시작하세요. 두 앱은 시작할 때 서로를 찾습니다.
- 하단 화면은 H.264 영상으로 전송되므로 상단 화면보다 1~2프레임 늦을 수 있습니다.
- 아직 실제 기기에서 시험하지 않았습니다. 문제가 있으면 두 기기에서 `adb logcat -s ScreenLink BananaScreen` 로그를 보내 주세요.
- 자세한 내용(영문): [azahar/README.md](azahar/README.md)

## 암호화된 NSP, 키와 펌웨어

설정 › 시스템 › **키와 펌웨어**에서 본인 콘솔의 키와 펌웨어를 넣을 수 있습니다. 앱에는 키나 펌웨어가 들어 있지 않고, 구하는 방법도 안내하지 않습니다. 가져온 파일은 앱의 비공개 저장소에만 보관되고, 같은 화면에서 지울 수 있습니다.

1. **prod.keys 가져오기…**로 본인 콘솔의 `prod.keys`를 넣습니다. NSP 안에 티켓이 없는 게임이 있으면 **title.keys 가져오기…**도 넣습니다.
2. (선택) **NCA 폴더에서 가져오기…** 또는 **.zip에서 가져오기…**로 펌웨어를 넣으면, 게임이 콘솔의 실제 글꼴(버튼 아이콘 포함)과 시스템 데이터(Mii 모델 등)를 씁니다. 펌웨어가 없으면 지금처럼 앱의 대체 글꼴을 씁니다.
3. **NSP 파일 선택…**에서 게임 NSP를 업데이트·DLC NSP와 함께 여러 개 고릅니다. 앱이 버전, DLC 수, 크기를 보여 주고, **.nup 저장…**을 누르면 저장할 위치를 고릅니다. 다 만들어지면 게임 목록에 바로 추가되고, 그다음은 일반 `.nup`과 똑같이 준비 → 플레이입니다.

- 게임 추가에서 암호화된 NSP를 고르면, 같은 폴더의 업데이트·DLC NSP와 함께 **.nup 만들기**를 바로 제안합니다.
- 여러 버전이 있으면 이 앱이 지원하는 빌드 중 가장 새 버전을, 없으면 가장 새 버전을 씁니다. DLC는 타이틀마다 가장 새 버전을 넣습니다.
- `.nup`은 NSP를 합친 만큼 공간이 필요합니다. 만드는 동안 앱을 열어 두세요(화면이 꺼지지 않게 유지합니다). 중지하거나 실패하면 만들던 파일은 지워집니다.
- 안 되는 경우와 이유: 키가 맞지 않음, 가져온 키보다 새 키 세대가 필요한 콘텐츠(콘솔 업데이트 후 키를 다시 가져오기), 티켓도 title.keys도 없는 타이틀 키, 본편 없이 업데이트만 있음, DLC만 있음, NCZ(압축 NSP), 클라우드 파일(먼저 휴대폰 저장소로 복사).
- 테스트 키로 만든 가짜 NSP와 가짜 펌웨어로만 검증했습니다. 실제 기기와 실제 게임에서는 아직 시험하지 않았습니다.

## 마인크래프트 (Minecraft for Nintendo Switch)

Bedrock 에디션(`0100D71004694000`) 업데이트 **1.26.62**의 프로필이 들어 있습니다. 원본 nxnative에서 옮겨 온 것이고, 상태는 **bring-up**이라 준비 상태 확인에 "아직 안드로이드에서 확인 중인 게임" 경고가 뜹니다.

- 본인 콘솔의 덤프 폴더나 `.nup`을 추가하거나, 암호화된 NSP(본편 + 1.26.62 업데이트)를 위의 **키와 펌웨어**로 `.nup`으로 만들어 추가한 뒤 준비 → 플레이합니다. 1.26.62가 아닌 버전은 이 APK가 지원하는 빌드가 아니라서 시작 전에 안내가 뜹니다.
- 이 게임은 NVN이 아니라 Vulkan으로 그립니다. 게임의 Vulkan 호출은 휴대폰 드라이버(시스템 드라이버 또는 Turnip)로 바로 갑니다. NVN 셰이더 라이브러리를 만들지 않아서 준비가 짧습니다.
- 게임이 `vkGetInstanceProcAddr`를 이름으로 찾는 호출(`nn::ro::LookupSymbol`)을 호스트가 처리하도록 고쳤습니다. 이것이 없으면 렌더러가 시작되지 않습니다.
- 원본은 Mac에서 타이틀, 첫 실행 안내, 로컬 월드까지 확인됐습니다. 휴대폰에서는 아직 실행해 보지 않았습니다. 온라인 기능(마켓플레이스, 서버, Realms)은 호스트가 오프라인이라 동작하지 않습니다.
- Minecraft: Nintendo Switch Edition, Minecraft Legends, Minecraft Dungeons는 NVN 게임이라 셰이더 표가 필요합니다. 원본 nxnative도 그 표를 저장소에 두지 않아서 여기에는 넣지 않았습니다. Minecraft Dungeons II(`0100A7C01B792000`)는 원래 프로필이 있습니다.

## 직접 빌드

GitHub Actions: `.github/workflows/android-zflip5.yml` (push 또는 Actions › **Build Z Flip5 APK** › Run workflow). 게임 목록은 실행할 때 `games` 입력(타이틀 ID, 쉼표 구분)으로 줄일 수 있습니다. 전체 게임 빌드는 약 1시간 걸립니다. `zflip5-v1` 같은 태그를 push하면 Releases에 APK가 올라갑니다.

서명 키: 저장소 Secret `NX_DEBUG_KEYSTORE`에 debug.keystore의 base64를 넣어 두면 빌드마다 같은 키로 서명되어 이전 버전 위에 업데이트 설치가 됩니다. 없으면 실행마다 새 키가 만들어지고, 업데이트하려면 앱을 지워야 합니다(팩과 세이브도 함께 지워지므로 먼저 백업하세요).

```sh
keytool -genkeypair -v -keystore debug.keystore -alias androiddebugkey -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
base64 -w0 debug.keystore   # 이 출력을 Settings › Secrets and variables › Actions › NX_DEBUG_KEYSTORE에
```

휴대폰만 있다면 Termux에서 `pkg install openjdk-21 gh`로 `keytool`과 `gh`를 설치하고, 위 `keytool` 명령으로 키를 만든 뒤 `gh auth login`을 하고 `base64 -w0 debug.keystore | gh secret set NX_DEBUG_KEYSTORE --repo <소유자>/<저장소>`로 넣으면 복사·붙여넣기가 필요 없습니다. `debug.keystore`는 저장소나 릴리스에 올리지 마세요. 공개 저장소에서는 누구나 그 키로 이 앱의 업데이트를 서명할 수 있게 됩니다. Secret을 넣은 뒤 처음 나오는 빌드는 이전 빌드와 키가 달라서 한 번 더 삭제 후 설치가 필요하고, 그 뒤로는 덮어 설치됩니다.

로컬 (Linux, NDK 28.2.13676358, .NET 10 SDK, zsh):

```sh
python3 scripts/fetch_online_deps.py
ANDROID_NDK_HOME=<ndk> android/ondevice/build.sh <work dir>
cd android/app && ./gradlew -PnxPackStage=<work dir>/stage -PnxApp=zflip5 apk   # → out/nxnative-android-zflip5.apk
```

`-PnxDevice=`(빈 값)로 빌드하면 원본 기본값이 되고, 이 경우에도 실제 Z Flip5에서는 튜닝이 켜집니다.

## Changes in this fork (English)

- `DeviceTune.java`: defaults for the Z Flip5, chosen for the highest frame rate at the panel's full resolution (on with `-PnxDevice=zflip5`, this fork's default, or on a phone whose `Build.MODEL` is SM-F731\*, SCG23 or SC-54D): Phone 1080p Game resolution (the panel's 1080 lines), the newest installed Turnip as the default GPU driver, Keep GPU clock up on (the KGSL floor at the highest clock with Turnip), frame generation on with a 120 fps target once the player's Lossless.dll is in the app, RAM saver on with 8 GB or less, and `DM_VK_IMG_HOLD=1 DM_VK_IMG_UPDATE_MS=1000` with 8 GB or less. The thermal cap keeps the host's default (severe). Each one is a default under the player's own settings, the per-phone recommendations and `env.txt`. The game log's `[nxlaunch] device tune:` line lists them.
- Host: `dm_thermal_now()` on Android (`vka_perf.c`, AThermal status mapped onto iOS's scale by `DM_THERMAL_CAP_AT`), so the existing thermal cap (`hle_nvn.c` `thermal_capped`, 30 fps until the phone has been cool for 30 s) works on Android (30 fps from the severe status by default, `DM_THERMAL_CAP_AT`). The frame limiter of a game whose speed follows its frame rate holds 30 fps under the same cap (`hle_fpslock.c` `limit_thermal`).
- Manifest: `android.game_mode_config` refuses the system's downscaling and frame rate override, and `GameLoad.java` reports the loading state (`GameManager.setGameState`) until the first frame.
- Launcher, every phone: a low-memory end of a game in the foreground steps that game's RAM saver default up one level (on, then Strong; the player's own switches win), and the exit notice says so ([A game ended for memory started again as it was](docs/reference/memory.md#a-game-ended-for-memory-started-again-as-it-was-android)).
- Tests: `dm/tools/tests/test_android_devicetune.py` (with `DeviceTuneJvmTest`).
- 3DS: Banana 3DS, the Azahar 3DS emulator with a USB second screen for the bottom screen, and Banana Screen, the second device's app, built by `scripts/build_azahar.sh` and `.github/workflows/android-azahar.yml` ([azahar/README.md](azahar/README.md)); the launcher's home screen has a 3DS button that opens it (`ThreeDs.java`).
- Shader chain: upstream's `dm/gfx/tools/dmsh_chain.lock` at `149f72c6` still named the translator sources from before `b798b0f9` (`xlate_source 7316b83422981976`), so `xlate_tree.py --check-lib` refused every translator built from that tree and no APK could be made from it. This fork sets the lock's `xlate_source` to the tree's (`b83bdd53a764bd10`, what `dmsh_chain.py --xlate-source-sha` prints) and regenerates the chain headers (`DMSH_CHAIN 1aab9272c8e0`, `DMSH_VK_CHAIN 056d285f9dd7`). The lock's Mac translator fingerprints stay upstream's (the Mac path is not built here). Fast Fusion's `vk_delta.tsv` (only shaders that do not build, `-`) moves to the new version; the other games' delta manifests are of the old one, so phones make a full shader build at Prepare.
- Keys and firmware: Settings › System › Keys and firmware imports the player's own `prod.keys`, `title.keys` and firmware; their encrypted NSPs (base, update, DLC) become one `.nup` ([android/README.md](android/README.md#keys-and-firmware)), and the host's `MountSystemData` mounts the imported system data first (`DM_SYSDATA_DIR`). AGENTS.md's Inputs rule says so; nothing ships keys or firmware.
- Minecraft for Nintendo Switch (Bedrock, `0100D71004694000`, 1.26.62): its profile from upstream nxnative ([its note](dm/games/0100D71004694000/README.md)), and the host's `nn::ro::LookupSymbol` answers a Vulkan name from the guest Vulkan layer ([Vulkan functions looked up by name](docs/reference/rendering.md#vulkan-functions-looked-up-by-name-android)). Not yet run on a phone.
- None of this was measured on a Z Flip5; it is chosen from the hardware and the project's Adreno 740 records.
