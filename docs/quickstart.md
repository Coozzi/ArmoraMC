# MCServer 26.3 개발 빌드 실행

GitHub의 `MCServer-v0.1.0-alpha-linux-arm64.zip`에는 Purpur #2662 기반 서버, ARM64 Linux 라이브러리와 LuckPerms Bukkit 5.5.96 설치 도구가 있습니다. Java 25와 Python 3은 별도로 준비합니다.

1. Linux ARM64 서버에 Java 25를 준비하고 ZIP을 비어 있는 전용 디렉터리에 풉니다. 루트 계정 대신 전용 일반 계정으로 실행합니다.
2. 기존 운영 월드와 분리한 환경에서 시작합니다. 아래 첫 명령은 공식 배포처에서 LuckPerms를 내려받아 해시를 검증합니다. 이미 `plugins/LuckPerms.jar`가 있다면 설치 명령을 생략하세요. 서버 첫 실행은 네트워크에서 Minecraft 의존성을 내려받습니다.
3. 실행 폴더에서 다음 명령을 실행합니다.

```sh
python3 deployment/scripts/stage-luckperms.py .
java -version
java -Xms1G -Xmx2G -jar server.jar --nogui
```

4. [Minecraft EULA](https://www.minecraft.net/eula)를 확인하고 동의하는 경우에만 생성된 eula.txt에 동의를 표시합니다. server.properties에서 접속 허용 범위, 인증, 화이트리스트 및 포트를 설정하고 다시 실행합니다.
5. 로컬 서버 콘솔에서 다음 명령으로 상태를 확인합니다.

```text
mcserver doctor
mcserver native status
lp info
stop
```

기본 설정은 OFF입니다. Java 전용 실행이 정상이며 ARM64 성능 입증 전까지 기본값을 유지하세요. 격리된 비교 검증에서는 mcserver.yml의 mode를 "SHADOW"로 변경하고 java에 --enable-native-access=ALL-UNNAMED를 추가합니다. NATIVE 운영 전환은 별도 [실기 검증](native-abi.md)과 [버전 잠금](recovery.md)을 거칩니다.

서버를 업데이트할 때는 기존 월드와 plugins 디렉터리를 백업합니다. 압축 파일에는 사용자 데이터와 EULA 동의 기록이 없습니다. Linux 운영 도구는 패키지의 tools 및 deployment 폴더를 참조하세요. 통합 테스트와 소스 빌드는 전체 프로젝트에서 진행합니다.
