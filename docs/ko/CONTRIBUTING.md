# ArmoraMC 기여 안내

[English](../../CONTRIBUTING.md) · **한국어** · [日本語](../ja/CONTRIBUTING.md) · [简体中文](../zh-CN/CONTRIBUTING.md) · [繁體中文](../zh-TW/CONTRIBUTING.md)

[빌드 안내](../architecture.md)부터 확인하세요. 프로젝트는 [Purpur](https://github.com/PurpurMC/Purpur)를 추적하며 고정된 상위 커밋은 [upstream.json](../../deployment/manifests/upstream.json)에 있습니다.

## 변경 작업

1. Git으로 포크를 복제하고 기본 브랜치에서 작업 브랜치를 만드세요.
2. JDK 25를 사용해 상위 패치를 적용하세요. 생성된 Minecraft 및 Paper 소스의 변경은 해당 Purpur 패치 디렉터리에 반영하세요. ArmoraMC 자체 Java 코드는 `purpur-server/src/main/java/org/mcserver`에 두세요.
3. 가속을 끈 상태에서 Java 경로를 테스트하세요. 네이티브 변경을 했다면 Zig 0.15.2를 사용해 `./gradlew testNative`도 실행하고 [검증 절차](../native-abi.md)에 따라 두 구현을 비교하세요.
4. [통합 테스트](../compatibility.md)에는 일회용 월드를 사용하세요. 서버 파일, 비공개 주소, 인증 정보, 생성된 소스, 플레이어 데이터를 커밋에 포함하지 마세요.
5. 변경 내용, 실행한 검사, 남은 제한 사항을 설명해 ArmoraMC에 풀 리퀘스트를 여세요.

최우선 목표는 ARM64에서 장시간 플레이할 때의 성능을 최대한 높이는 것입니다. [벤치마크 안내](../benchmarking.md#performance-priority)에 따라 하드웨어, 작업 부하, 각 모드의 결과를 보고하세요. 틱 처리 시간 p99, 시간 예산을 초과한 틱 수, 최적화한 작업의 지연 시간과 자원 사용량을 포함하세요.

## 문제 제보

보안 문제는 [비공개 제보 절차](SECURITY.md)를 따르세요.

[이슈 양식](https://github.com/Coozzi/ArmoraMC/issues/new/choose)을 사용하세요. 수정되지 않은 Purpur에서도 같은 동작을 확인했다면 버전과 결과를 포함하세요. 상위 프로젝트의 문제는 [Purpur 기여 안내](https://github.com/PurpurMC/Purpur/blob/HEAD/CONTRIBUTING.md)에 따라 제보하세요.
