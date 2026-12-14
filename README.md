# MCServer · v0.1.0-alpha

Minecraft Java 26.3 · Purpur #2662 기반 포크 · JDK 25 · Zig 0.15.2

Purpur가 월드와 플러그인을 관리합니다. Zig는 청크 저장 과정에서 4비트 팔레트를 재포장합니다. 가속 기본값은 **OFF**입니다.

**실험 단계** · 인덱스 4,096개를 재포장할 때 FFM과 복사를 포함한 Zig NEON의 처리 시간은 Java에 비해 ARM64 Linux VM에서 14.6% 짧았고 Galaxy A23에서 25.3% 길었습니다. VM의 반복 저장 시험에서 저장 시간과 틱 p99 기준을 통과하지 못해 가속을 기본으로 끄고 있습니다.

| 문서 | 내용 |
|---|---|
| [빌드와 아키텍처](docs/architecture.md) | Java 단독 서버, ARM64 패키지, 패치 관리 |
| [네이티브 ABI](docs/native-abi.md) | 메모리 계약, 검증, 성능 판정 |
| [호환성 검사](docs/compatibility.md) | LuckPerms, 격리된 접속·재시작 테스트 |
| [운영과 복구](docs/recovery.md) | 버전 고정, 권한 추적, 장애 복구 |
| [개발 빌드 검증](docs/validation.md) | Windows 통합 시험과 Linux 운영 도구 검증 |
| [ARM64 Linux VM 측정](docs/arm64-vm.md) | 6GB로 제한한 격리 환경에서 저장, 재시작과 NEON 검증 |
| [Android 실기 측정](docs/android-a23.md) | Galaxy A23의 Java·Zig 비교와 검증 범위 |

## v0.1.0-alpha 시작하기

[Linux ARM64 다운로드](https://github.com/Coozzi/MCServer/releases/tag/v0.1.0-alpha) · [실행 안내](docs/quickstart.md) · [소스 빌드](docs/architecture.md)

Java 25와 Python 3을 준비하고 실행용 ZIP을 새 폴더에 풉니다. 해당 폴더에서 첫 명령으로 LuckPerms Bukkit 5.5.96을 내려받고 SHA-256을 확인합니다.

```sh
python3 deployment/scripts/stage-luckperms.py .
java -Xms1G -Xmx2G -jar server.jar --nogui
```

첫 실행 후 [Minecraft EULA](https://www.minecraft.net/eula)를 검토하고 동의한 경우에만 서버를 계속 실행하세요. 이 프리릴리스는 새 테스트 월드에서 사용하세요. GitHub의 자동 생성 소스 압축에는 실행용 JAR이 없습니다. 소스 빌드에는 Git으로 복제한 저장소를 사용합니다.

## 프로젝트와 라이선스

[Purpur #2662 소스](https://github.com/PurpurMC/Purpur/tree/f819952d96ff5fa5304ddcd0a15616a0bfb58174)를 기반으로 하는 독립 포크입니다. MCServer 관련 문제는 [이 저장소의 이슈](https://github.com/Coozzi/MCServer/issues)에 남겨 주세요. 로그에서 접속 주소와 계정 정보, 인증 정보를 제거하세요.

[MIT 라이선스](LICENSE)와 각 패치 헤더의 고지를 확인하세요. 기반 프로젝트의 라이선스와 고지는 [Purpur](https://github.com/PurpurMC/Purpur), [Paper](https://github.com/PaperMC/Paper), [paperweight](https://github.com/PaperMC/paperweight)에서 확인할 수 있습니다.
