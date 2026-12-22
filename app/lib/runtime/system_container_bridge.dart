import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

/// The system container's part of [RuntimeStatus] (native SystemEngine.status), read from the
/// same flat status map; kept out of runtime_bridge.dart (upstream's) along with its channel.
class SystemStatus {
  const SystemStatus({
    this.engineEnabled = false,
    this.engineFailed = false,
    this.engineActive = false,
    this.image,
    this.imageInstalled,
    this.running = false,
    this.busy = false,
    this.dockerTakeover = true,
    this.lanAccess = false,
    this.storage,
    this.backups,
  });

  factory SystemStatus.fromMap(Map<Object?, Object?> map) => SystemStatus(
    engineEnabled: map['systemEngineEnabled'] == true,
    engineFailed: map['systemEngineFailed'] == true,
    engineActive: map['systemEngineActive'] == true,
    image: map['systemImage'] as String?,
    imageInstalled: map['systemImageInstalled'] as String?,
    running: map['systemContainerRunning'] == true,
    busy: map['systemContainerBusy'] == true,
    dockerTakeover: map['dockerTakeover'] == true,
    lanAccess: map['lanAccess'] == true,
    storage: switch (map['systemStorage']) {
      final Map<Object?, Object?> m => SystemStorage(
        ceiling: (m['ceiling'] as num?)?.toInt() ?? 0,
        used: (m['used'] as num?)?.toInt() ?? 0,
      ),
      _ => null,
    },
    backups: switch (map['systemBackups']) {
      final List<Object?> list => [
        for (final m in list.whereType<Map<Object?, Object?>>())
          SystemBackup(
            name: m['name'] as String? ?? '',
            bytes: (m['bytes'] as num?)?.toInt() ?? 0,
            modified: (m['modified'] as num?)?.toInt() ?? 0,
          ),
      ],
      _ => null,
    },
  );

  /// The engine in the system container: saved choice, failed with this runtime, running.
  final bool engineEnabled;
  final bool engineFailed;
  final bool engineActive;

  /// Version of the system image this build carries (null: none for this ABI), and of the unpacked one.
  final String? image;
  final String? imageInstalled;

  /// The container runs (a daemon, independent of the engine); a start, stop or delete is under way.
  final bool running;
  final bool busy;

  /// The app owns the container's Docker configuration (daemon.json).
  final bool dockerTakeover;

  /// Enable external access to wildcard IPv4 TCP publications by Docker and Podman.
  final bool lanAccess;

  /// The Docker/Podman storage image: its ceiling and what it takes on the phone (null before the first start).
  final SystemStorage? storage;

  /// Backups in Download/DSH-Go/backups, newest first; null without 「访问手机文件」.
  final List<SystemBackup>? backups;

  /// The native keys, for [RuntimeStatus.launchDiagnostics].
  Map<String, Object?> toMap() => {
    'systemEngineEnabled': engineEnabled,
    'systemEngineFailed': engineFailed,
    'systemEngineActive': engineActive,
    'systemImage': image,
    'systemImageInstalled': imageInstalled,
    'systemContainerRunning': running,
    'systemContainerBusy': busy,
    'dockerTakeover': dockerTakeover,
    'lanAccess': lanAccess,
    'systemStorage': storage == null ? null : {'ceiling': storage!.ceiling, 'used': storage!.used},
    'systemBackups': backups == null
        ? null
        : [for (final b in backups!) {'name': b.name, 'bytes': b.bytes, 'modified': b.modified}],
  };
}

/// The system container's Docker/Podman storage, in bytes.
class SystemStorage {
  const SystemStorage({required this.ceiling, required this.used});

  final int ceiling;
  final int used;
}

/// One backup of the system container; [modified] in epoch milliseconds.
class SystemBackup {
  const SystemBackup({required this.name, required this.bytes, required this.modified});

  final String name;
  final int bytes;
  final int modified;
}

/// One system container requirement (native SystemCheck). [detail] is a stable
/// code, or the launcher's own failure line for the trial. An [optional] item
/// never blocks the launch.
class SystemCheckItem {
  const SystemCheckItem({
    required this.key,
    required this.ok,
    this.detail,
    this.missing = const [],
    this.optional = false,
  });

  factory SystemCheckItem.fromMap(Map<Object?, Object?> map) => SystemCheckItem(
    key: map['key'] as String? ?? '',
    ok: map['ok'] == true,
    optional: map['optional'] == true,
    detail: map['detail'] as String?,
    missing: [for (final option in map['missing'] as List<Object?>? ?? const []) if (option is String) option],
  );

  final String key;
  final bool ok;
  final bool optional;
  final String? detail;

  /// For a `kconfig:` item that is off: the options (without `CONFIG_`) not built in.
  final List<String> missing;
}

/// Dart side of the `dsh/system` channel (native SystemPlugin). Its status arrives with the
/// runtime's ([RuntimeStatus.system]).
class SystemContainerBridge {
  SystemContainerBridge({MethodChannel? methods}) : _methods = methods ?? const MethodChannel('dsh/system');

  final MethodChannel _methods;

  /// The system container's requirements (seconds): root, kernel namespaces, KernelSU's
  /// no-new-privs and a trial su it must refuse, cgroup2, the launcher, an image and (as
  /// warnings) kernel options it does without.
  Future<List<SystemCheckItem>> check() async {
    final items = await _methods.invokeListMethod<Map<Object?, Object?>>('check') ?? const [];
    return [for (final item in items) SystemCheckItem.fromMap(item)];
  }

  /// The engine in the system container; like Direct, only while the engine is stopped.
  Future<void> setEngine(bool enabled) => _methods.invokeMethod<void>('setEngine', {'enabled': enabled});

  /// The app owns the container's Docker daemon.json; applies on the next container start.
  Future<void> setDockerTakeover(bool enabled) => _methods.invokeMethod<void>('setDockerTakeover', {'enabled': enabled});

  /// 「局域网访问容器」; a running container follows within two seconds.
  Future<void> setLanAccess(bool enabled) => _methods.invokeMethod<void>('setLanAccess', {'enabled': enabled});

  /// `start`, `stop`, `delete`, `grow` (the storage's ceiling), `backup` or `restore` ([name]: a backup) the
  /// system container: seconds to minutes (a first start unpacks the image, a backup copies everything).
  Future<void> action(String action, {String? name}) =>
      _methods.invokeMethod<void>('action', {'action': action, 'name': ?name});

  /// 「退出 DSH Go（含容器）」: the native confirm dialog, which then ends the app.
  Future<void> quit() => _methods.invokeMethod<void>('quit');
}

final systemContainerBridgeProvider = Provider<SystemContainerBridge>((ref) => SystemContainerBridge());
