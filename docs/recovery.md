# 운영과 복구

## 배포 구조

Linux ARM64에서 JDK 25와 Python 3.10 이상, PyYAML을 준비합니다. 저장소의 tools와 integration-tests 디렉터리는 /opt/mcserver 아래 동일 구조로 설치합니다. 서비스 계정은 mcserver를 사용합니다. 운영 서버에는 별도 설치 폴더를 사용하고 테스트용 MCProbe를 배포하지 않습니다.

```text
/srv/mcserver/
  current -> releases/active
  previous -> releases/last-good
  state/
  releases/
    active/
      jdk/  server.jar  libmc_native.so  mcserver.yml
      cache/  libraries/  versions/  plugins/
      world/  config/  logs/
      release.lock
    last-good/
      ...
      verified.sha256
```

각 릴리스는 별도 데이터 복사본을 사용합니다. 활성 월드와 권한 저장소를 두 프로세스가 동시에 사용하면 안 됩니다. 이 절차는 LuckPerms의 기본 로컬 H2 구성을 기준으로 합니다. 외부 데이터베이스는 해당 시스템의 백업 절차가 추가로 필요합니다.

1. 릴리스 폴더에 독립적인 JDK 25 전체와 배포 파일을 배치합니다. 운영 주소, 인증, 화이트리스트, 포트를 설정합니다. 외부에 노출하기 전에 격리 환경에서 Java 단독으로 시작하고 중지해 Paperclip과 플러그인 의존성을 준비합니다.
2. 서비스가 중지된 상태에서 월드, 플레이어 데이터, 플러그인 설정과 권한 저장소를 하나의 일관된 백업으로 보존합니다. 원본을 유지하고 복사본에서 복구 검증을 수행합니다.
3. 관리자 소유로 릴리스 코드, JAR, 라이브러리, 설정, 잠금 파일과 심볼릭 링크를 관리합니다. 실행 계정에 코드 교체나 상위 폴더의 이름 변경 권한을 부여하지 않습니다. 로그, 월드, 플러그인 데이터, 서버가 갱신하는 상태 파일과 state만 쓰기 가능하게 준비합니다. 서비스 파일은 root 소유 0644로 설치합니다.
4. 새 릴리스에서 아래 명령을 실행합니다. version lock은 기존 잠금 파일을 덮어쓰지 않습니다. 소프트웨어를 바꿀 때 새 릴리스 폴더를 만듭니다.

```sh
python3 tools/mcserver --instance /srv/mcserver/releases/active doctor
python3 tools/mcserver --instance /srv/mcserver/releases/active version lock
python3 tools/mcserver --instance /srv/mcserver/releases/active version verify
```

doctor는 이름, 진입점, 의존성, 알려진 JAR 해시, API 클래스 후보를 확인합니다. 중첩 코드와 리플렉션은 실제 검증이 필요합니다. 클래스 이름 검사는 메서드 시그니처까지 보증하지 않습니다. 누락된 필수 의존성과 해시 불일치는 기동을 차단합니다.

5. 동일한 파일 조합으로 시작, 접속, 저장, 종료와 복구를 확인한 후 관리자가 release.lock 파일의 SHA-256 값 한 줄을 verified.sha256에 기록합니다. 이것이 이전 릴리스 복구 조건입니다. **임의로 검증 완료 파일을 생성하지 마세요.**
6. 네이티브 기본값은 OFF입니다. [ARM 검증](native-abi.md)을 통과한 조합만 NATIVE로 구성하고 새 릴리스 잠금을 생성합니다. 해당 장비에서 검증한 관리자가 이 잠금 파일의 SHA-256 한 줄을 native.approved에 기록해야 서비스가 NATIVE를 허용합니다. 검증 보고서를 별도로 보관합니다. 코드 또는 버전이 변경되면 다시 검증합니다.
7. 관리자가 current와 previous를 각각 검증한 릴리스로 연결합니다. 제공된 systemd 유닛을 설치하기 전 Linux 파일 권한과 쓰기 경로를 시험합니다. supervisor가 서버 생명주기 동안 잠금을 보유하도록 항상 serve를 통해 실행합니다.

## 진단과 장애 처리

| 상황 | 절차 |
|---|---|
| 시작 직후 | 최초 5분간 서버 로그, 필수 플러그인, 월드 접속, 모드와 메모리 사용 확인 |
| 첫 1시간 | spark로 TPS, MSPT, GC와 저장 지연 측정. 지속적인 50ms 초과나 저장 지연 증가 시 Java 기준선으로 복귀 |
| 권한 문제 | 대화형 로컬 콘솔에서 mcserver permission trace 플레이어명 실행, 문제 재현 후 같은 명령으로 최근 128건 조회. mcserver permission trace stop으로 종료 |
| 가속 진단 | 콘솔에서 mcserver native status 실행. eligible, calls, nativeNs, fallback, mismatch, bufferBytes 및 틱 지표 확인 |
| 불일치 | 즉시 Java로 복귀한 기록 확인. 해당 네이티브 조합은 재검증할 때까지 비활성화 |
| JVM 비정상 종료 | systemd 재시작과 state/force-java 확인. 원인 해소와 백업 검증 후 서버가 멈춘 상태에서 관리자가 플래그를 해제 |
| 해시 불일치 | 서비스 정지 유지. 기존 잠금 파일 재생성으로 우회하지 말고 검증된 이전 조합 사용 |
| 저장 이상 | 즉시 서비스 중지. 사고 당시 데이터 보존, 별도 디렉터리에서 백업과 권한 확인. 복구 시점 이후 변경 손실 검토 |

대화형 콘솔 명령은 JVM 내부에서 실행됩니다. systemd 유닛은 기본적으로 대화형 콘솔을 제공하지 않습니다. 원격 명령 포트는 열지 않습니다.

## 버전 복구

먼저 현재 데이터를 보존하고 동일 버전에서 가속만 끄는 방법을 사용합니다. 중지 후 state/force-java 파일을 생성하면 버전 잠금을 수정하지 않고 Java 전용으로 복구할 수 있습니다.

버전 복구가 필요하면 서비스가 완전히 중지된 뒤 이전 릴리스의 백업 시점과 데이터 호환성을 확인합니다. python3 tools/mcserver version rollback은 이전 버전의 해시를 검사하고 current 링크를 원자적으로 교체합니다. 서버를 자동으로 켜거나 월드를 덮어쓰지 않습니다. 이전 릴리스의 데이터가 오래됐을 수 있으므로 복사본에서 저장한 블록, 권한, 접속을 확인한 뒤 서비스를 재개합니다. 필요한 경우 운영자가 별도 백업에서 데이터를 복원합니다.
