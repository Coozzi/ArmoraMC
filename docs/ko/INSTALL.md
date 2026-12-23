# ArmoraMC 설치

[English](../../INSTALL.md) · **한국어** · [日本語](../ja/INSTALL.md) · [简体中文](../zh-CN/INSTALL.md) · [繁體中文](../zh-TW/INSTALL.md)

[개요](README.md) · [보안](SECURITY.md) · [소스에서 빌드](../architecture.md)

## 요구 사항

Linux ARM64에서 Java 25, `unzip`, `sha256sum`을 갖춘 별도의 테스트 디렉터리를 사용하세요. 표준 서버 실행에는 Java 25만 필요합니다. Python 3은 선택 설치 프로그램 및 관리 도구를 사용할 때만 필요합니다. 서버는 관리자 권한이 없는 전용 계정으로 실행하세요. 최초 실행 시 의존성을 내려받으려면 인터넷 연결이 필요합니다. 운영 데이터는 테스트 환경과 분리하세요.

## 확인 및 압축 해제

ZIP과 SHA256SUMS는 반드시 같은 배포본의 파일을 사용하세요. GitHub 공개 전에는 후보 빌드와 함께 제공된 파일을 사용하세요.

[동일한 릴리스](https://github.com/Coozzi/ArmoraMC/releases)에서 **ArmoraMC-v1.1.0-alpha-linux-arm64.zip**과 **SHA256SUMS**를 다운로드하세요. 자동 생성된 소스 아카이브에는 실행 가능한 JAR이 없습니다. 다운로드한 디렉터리에서 다음 명령을 실행하세요. 검증에 실패하면 중단하세요.

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v1.1.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -version
```

## 서버 시작

플러그인이 없어도 서버를 시작할 수 있습니다. 기본 설정에서 필수 플러그인은 없습니다.

```sh
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

[Minecraft EULA](https://www.minecraft.net/eula)를 검토하세요. 동의하는 경우에만 생성된 `eula.txt`에서 `eula=true`로 설정하세요. 예시 명령은 Java 힙 2 GiB를 사용하고, 짧은 테스트에서 프로세스는 약 600MB를 더 사용했습니다. 플러그인을 쓰면 여유를 더 두세요. 세 `-XX` 옵션은 [플레이어 10명을 모의한 ARM64 테스트](../gameplay.md)에서 느린 틱과 메모리 정리로 멈추는 시간을 줄였습니다. Huge page를 쓰려면 Linux가 필요하고 커널이 이를 허용해야 합니다. 커널이 허용하지 않으면 Java가 경고를 출력하고 이 기능 없이 시작합니다. 다른 운영체제에서는 `-XX:+UseTransparentHugePages`를 빼세요. 여러 플레이어가 새 지형을 탐험한다면 힙을 2 GiB보다 작게 설정하지 마세요.

다음에 서버를 시작하기 전에 `server.properties`를 편집하세요. 로컬 테스트에서는 연결을 같은 컴퓨터로 제한하고 인증을 요구하도록 다음 설정을 사용하세요. [Paper 서버 설정](https://docs.papermc.io/paper/reference/server-properties/)을 참고하세요.

```properties
server-ip=127.0.0.1
online-mode=true
white-list=true
enable-rcon=false
```

같은 Java 명령으로 서버를 다시 시작하세요. 시작이 완료되면 서버 콘솔에서 확인합니다.

```text
armoramc doctor
armoramc native status
```

doctor 명령이 필수 플러그인이 없음을 확인하고 네이티브 모드가 `OFF`인지 확인하세요. 콘솔에서 `whitelist add <player>`를 실행해 테스트 플레이어를 추가한 뒤 같은 컴퓨터의 Minecraft Java 26.3 클라이언트로 접속하세요. `stop`을 사용해 저장을 완료하고 서버를 정상 종료하세요.

## 리전 압축 실험 옵션

테스트용 월드 복사본에서 `-jar` 앞에 `-Darmoramc.fastRegionDeflate=true`를 넣으면 DEFLATE 압축 레벨 1을 시험할 수 있습니다. 네이티브 가속이 OFF여도 작동하는 Java 옵션이며 저장 공간을 더 사용할 수 있습니다. 옵션을 제거하고 재시작하면 이후 저장부터 기본 압축으로 돌아갑니다. 기존 청크도 그대로 읽을 수 있습니다.

## 선택 사항인 LuckPerms 설치

Python 3은 선택 사항인 플러그인 설치 프로그램 및 관리 도구에 필요합니다. LuckPerms를 설치하려면 서버를 중지한 다음 아래 명령으로 고정된 LuckPerms Bukkit 5.5.96을 설치하세요. 설치 도구는 SHA-256을 검증하며 기존 JAR을 덮어쓰지 않습니다.

```sh
python3 deployment/scripts/stage-luckperms.py .
```

서버를 다시 시작한 뒤 `lp info`로 LuckPerms 상태를 확인할 수 있습니다. 시작할 때 이 플러그인을 필수로 지정하려면 `mcserver.yml`의 `plugins` 아래에 `required: [LuckPerms]`를 설정하세요. 다른 설정은 그대로 유지하세요. 사용자 설정에서 LuckPerms를 명시적으로 필수 지정한 경우에는 계속 필수로 취급됩니다. 격리된 호환성 테스트는 설계상 LuckPerms를 필요로 합니다.

## 문제 해결

- **Java 버전이 맞지 않음** — 서버를 시작하는 데 사용한 셸 또는 서비스 계정에서 `java -version`을 확인하세요.
- **네이티브 오류** — `mcserver.yml`에서 `native.mode`를 `"OFF"`로 설정하고 재시작하세요. 격리된 SHADOW 테스트는 [네이티브 ABI 안내](../native-abi.md)를 참고하세요.

## 업그레이드 및 롤백

`stop`을 실행하고 서버 프로세스가 종료될 때까지 기다린 다음 전체 인스턴스와 외부 권한 데이터베이스를 백업하세요. 새 아카이브를 새 디렉터리에서 검증하세요. 백업 사본을 해당 디렉터리에 복원하되 새 바이너리는 유지하고 로그인, 권한, 저장, 재시작을 테스트하세요. 테스트 중에는 기존 인스턴스를 정지 상태로 유지하세요. 되돌리려면 새 인스턴스를 중지하고 기존 백업과 짝이 맞는 이전 바이너리를 사용하세요. 호환되는 백업 없이 업그레이드한 월드를 이전 빌드에서 열지 마세요. [운영 및 복구](../recovery.md)를 참고하세요.
