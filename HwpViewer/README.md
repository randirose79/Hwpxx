# 한글뷰어 (HwpViewer) — 안드로이드

HWP(5.0 이상)·HWPX 문서를 휴대폰 화면에 맞게 읽기 편하게 보여주는 뷰어 앱.
외부 라이브러리 없이 순수 Android SDK(Java)만 사용.

## 빌드
1. Android Studio(최신판)에서 `HwpViewer` 폴더 열기 → Gradle 동기화 대기
2. 메뉴 **Build > Build App Bundle(s) / APK(s) > Build APK(s)**
3. `app/build/outputs/apk/debug/app-debug.apk` 를 휴대폰에 복사해 설치
   (또는 USB 디버깅 연결 후 ▶ Run)

## 기능
- 파일 선택기로 열기 + 최근 문서 목록 (길게 누르면 삭제)
- 파일 앱·카카오톡·메일에서 HWP 파일 눌러 "한글뷰어로 열기", 공유로 열기
- **쪽 보기**(기본): 한글이 저장한 줄·쪽 배치, 용지 크기, 여백을 그대로 재현
- **모바일 보기**: 화면 폭에 맞춘 재배치, 가−/가+ 글자 크기 (메뉴 ⋮ 에서 전환)
- 큰 문서(수백 MB)도 메모리에 다 올리지 않고 변환
- 글자 크기·굵게·기울임·밑줄·색, 문단 정렬, 표(셀 병합·배경색), 그림(JPG/PNG/GIF/BMP)
- 수식(스크립트 텍스트로 표시), 각주/미주(문서 끝에 모아서 표시), 글상자 속 글
- 인쇄 / PDF로 저장, 원본 파일 공유

## 제한
- 휴대폰에 한글 글꼴(함초롬 등)이 없어 글자 모양·폭은 조금 다름 (줄바꿈 위치는 한글과 동일)
- 글 뒤로/앞으로 배치한 그림·글상자는 정확한 위치가 아닌 본문 흐름 속에 표시
- 암호 문서, 배포용 문서, HWP 3.0 이하 구버전 미지원
- WMF/EMF 그림, 차트·OLE 개체는 "그림" 자리 표시로 대체
- 머리말/꼬리말·쪽번호는 표시하지 않음

## 구조
- `parser/CfbReader` : HWP 컨테이너(OLE 복합파일) 읽기
- `parser/HwpParser` : HWP 5.0 레코드 → HTML
- `parser/HwpxParser`: HWPX(zip+XML) → HTML
- `ViewerActivity`   : 백그라운드 변환 후 WebView 표시
