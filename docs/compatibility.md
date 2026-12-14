# 플러그인 검증

## 적용 범위

첫 기준은 Purpur 26.3 #2662와 LuckPerms Bukkit 5.5.96입니다. 다른 JAR, NMS 직접 참조, 리플렉션, 개별 플러그인의 네이티브 의존성은 별도로 검증합니다. Java 25, Git, Python 3, Zig 0.15.2로 빌드합니다. 운영 도구에는 Linux와 PyYAML이 필요합니다.

평소처럼 plugins 디렉터리에 JAR을 설치합니다. 기본 설정에서 LuckPerms가 없거나 활성화되지 않으면 접속을 받기 전에 기동이 실패합니다. 운영 진단은 [운영 문서](recovery.md)를 참조하세요.

## 로컬 통합 검증

테스트는 127.0.0.1:25598에서만 동작합니다. 클라이언트는 로그인, 설정 완료, 위치 확인, 명령, 연결 유지만 처리합니다. 격리된 오프라인 서버에 MCTest 한 명을 등록하고 비관리자 권한으로 접속합니다. 월드 파일과 플러그인 데이터가 없는 새 폴더에서만 시작하세요.

아래 예시는 Minecraft EULA를 검토하고 동의한 경우에만 사용합니다. 각 모드마다 다른 작업 디렉터리를 사용합니다. 서버를 동시에 실행하지 않습니다.

```sh
repo="$PWD"
python3 integration-tests/prepare.py build/mcserver/server.jar /srv/mcserver-tests/shadow \
  --mode SHADOW --library build/mcserver/libmc_native.so --accept-eula
cd /srv/mcserver-tests/shadow
python3 "$repo/integration-tests/smoke.py" --mode SHADOW
```

- OFF는 --library 생략이 가능합니다. Windows 개발 PC에서는 SHADOW와 NATIVE 테스트에 native/zig-out/bin/mc_native.dll을 사용합니다. x86_64에서는 scalar로 검증합니다.
- NATIVE 테스트의 승인 플래그는 격리된 픽스처에 한정됩니다. 이 검증으로 운영 가속을 자동 승인하지 않습니다.
- --repeat는 이 도구가 만든 폐기 가능한 테스트 폴더에서만 사용합니다. 재검증은 매번 새 폴더를 권장합니다.
- 운영 서버에는 MCProbe.jar, 테스트 server.properties, whitelist.json을 설치하지 않습니다. 테스트는 운영 네트워크 인증, 외부 접속, 실제 플레이 및 동시 사용자 부하를 검증하지 않습니다.

## 통과 기준

| 검증 | 관찰값 |
|---|---|
| 시작 | LuckPerms 활성화와 lp info 응답 |
| 최초 접속 | op=false, 권한 없음, 실행 횟수 0 |
| 그룹 권한 부여 | 명령 실행 횟수 1 |
| 다른 리스너의 취소 | MONITOR가 취소를 관측하고 실행 횟수 유지 |
| 사용자 명시적 거부 | 그룹 상속보다 우선하며 부작용 없음 |
| 거부 해제와 재접속 | 허용 상태 유지 |
| 1차 재시작 | 허용 유지, 저장했던 에메랄드 블록 존재 |
| 그룹 회수 후 2차 재시작 | 거부 유지, 저장 블록 존재 |
| 네이티브 | 모드 일치, 실제 대상 호출, 결과 불일치와 예외 복귀 0회 |
| 콘솔 추적 | mcserver.test.use에 대한 판정 확인 |

별도 서버 간 자동 비교 플랫폼은 후속 과제입니다. 현재 테스트는 개별 서버의 관찰값을 위 기준에 맞춰 검증합니다.
