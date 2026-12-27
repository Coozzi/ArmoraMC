# ArmoraMC

[English](../../README.md) · **한국어** · [日本語](../ja/README.md) · [简体中文](../zh-CN/README.md) · [繁體中文](../zh-TW/README.md)

**ARM64 Linux에서 Minecraft Java Edition 26.3을 실행하기 위한 실험적인 Purpur 포크입니다.**

Purpur가 월드, 틱 루프, 플러그인을 처리합니다. ArmoraMC는 Java 25 Foreign Function & Memory API를 사용해 ARM NEON에서 Zig로 구현한 4비트 청크 팔레트 패킹을 시험합니다. 네이티브 가속은 기본적으로 **OFF**입니다.

[릴리스 목록](https://github.com/Coozzi/ArmoraMC/releases) · [설치 안내](INSTALL.md) · [보안](SECURITY.md) · [기여하기](CONTRIBUTING.md) · [ARM64 결과](../arm64-worker-matrix.md)

**[v1.1.0-alpha](../releases/v1.1.0-alpha.md)** · 이 시험 빌드는 틱마다 하는 작업과 메모리 사용량을 줄였고, ARM64에서 조명 변경이 사라지던 오류를 고쳤습니다. 새 시작 명령은 메모리 정리 시간을 줄입니다. 이러한 변경으로 [스크립트로 진행한 일반 플레이](../gameplay.md)에서 긴 틱이 줄었습니다. 몹의 길 찾기를 빠르게 하고 월드 저장 중 서버가 멈추는 시간을 줄이기 위한 실험 기능도 들어 있으며 기본적으로 꺼져 있습니다. 물리 ARM64 서버에서의 게임플레이 성능은 아직 검증되지 않았습니다.

이전 측정 결과 · [v0.3.0-alpha](../benchmark-v03.md) · [v0.2.0-alpha](../benchmark-v02.md)

## 알파 버전 사용해 보기

새 테스트 월드를 사용하세요. 이 릴리스는 Java 25를 사용하는 Linux ARM64를 대상으로 합니다. Python 3은 선택 설치 프로그램 및 관리 도구를 사용할 때만 필요합니다. ZIP과 SHA256SUMS는 반드시 같은 배포본의 파일을 사용하세요. GitHub 공개 전에는 후보 빌드와 함께 제공된 파일을 사용하세요.

`ArmoraMC-v1.1.0-alpha-linux-arm64.zip` · `SHA256SUMS`

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v1.1.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

서버는 플러그인 없이 시작할 수 있으며 LuckPerms는 선택 사항입니다. 원한다면 [설치 안내](INSTALL.md)의 선택 설치 절차를 따르세요. 최초 실행 시 Minecraft 의존성을 다운로드합니다. [Minecraft EULA](https://www.minecraft.net/eula)를 검토하고 동의하는 경우에만 수락하세요. 플레이어 접속을 허용하기 전에 [설치 안내](INSTALL.md)를 따르세요.

ArmoraMC의 이전 이름은 MCServer입니다. 콘솔에서 `armoramc native status`를 실행해 가속 상태를 확인하세요. `mcserver.yml` 파일, `mcserver` 콘솔 명령, 권한 노드, 배포 경로는 기존과 호환됩니다.

## 벤치마크 결과

**일반 플레이.** ARM64 KVM 가상 머신에서 스크립트로 움직이는 플레이어들이 한 월드를 플레이했고, 두 서버 모두 위 시작 명령을 썼습니다. 플레이어 30명일 때 v1.1.0-alpha는 Purpur 2662보다 [50ms를 넘는 틱이 88% 적었고](../gameplay.md), 평균 틱은 24.7ms에서 20.7ms로 줄었습니다. 9명일 때는 그런 틱이 33개에서 3개로 줄었습니다. Galaxy A23에서는 이전 빌드가 더 빠르지 않았으며, 물리 ARM64 Linux 서버에서는 시험하지 않았습니다.

**네이티브 가속.** 첫 알파 버전에서는 FFM과 버퍼 복사를 포함해 배치당 팔레트 항목 4,096개를 시험했습니다. 측정 시간은 기기에 따라 달랐습니다.

| 플랫폼 | Java | Zig NEON | 시간 변화 |
|---|---:|---:|---:|
| [ARM64 Linux VM](../arm64-vm.md) | 1.785 µs | 1.524 µs | −14.6% |
| [Galaxy A23](../android-a23.md) | 5.473 µs | 6.856 µs | +25.3% |

VM의 강제 저장 테스트에서는 총 저장 시간이 7.4% 증가했고 p99 틱 시간은 7.3% 증가했습니다. 테스트는 CPU 한 개 분량의 시간과 메모리 파일 시스템을 사용했습니다. 이 결과만으로 TPS 향상을 입증할 수 없습니다. 격리된 테스트 외에는 가속을 끄세요.

## 문서

| 안내서 | 주제 |
|---|---|
| [아키텍처](../architecture.md) | Purpur 패치, Java 빌드, Zig 0.15.2, ARM64 패키징 |
| [네이티브 ABI](../native-abi.md) | 메모리 소유권, 검증, 벤치마크 |
| [호환성](../compatibility.md) | LuckPerms, 로그인, 권한, 저장, 재시작 |
| [운영 및 복구](../recovery.md) | 진단, 버전 고정, 롤백 |
| [검증 기록](../validation.md) | 버전별 테스트 결과와 한계 |

## 상위 프로젝트 및 라이선스

ArmoraMC는 [Purpur 빌드 2662](https://github.com/PurpurMC/Purpur/tree/f819952d96ff5fa5304ddcd0a15616a0bfb58174)와 [Paper 26.3 빌드 278](https://github.com/PaperMC/Paper/tree/3ea487e49eb132f29170873cde9bf5816a4dfda3)을 기반으로 한 독립 포크입니다. [ArmoraMC 문제 제보](https://github.com/Coozzi/ArmoraMC/issues). 로그를 공유하기 전에 인증 정보, 플레이어 식별 정보, 비공개 주소를 삭제하세요.

[MIT 라이선스](../../LICENSE), 개별 패치 헤더, [Purpur](https://github.com/PurpurMC/Purpur), [Paper](https://github.com/PaperMC/Paper), [paperweight](https://github.com/PaperMC/paperweight)의 상위 프로젝트 고지를 확인하세요.
