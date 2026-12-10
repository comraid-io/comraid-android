# API compatibility policy

How the ComRaid Android SDK keeps host apps working across releases.

## What is public

Public API is the `com.comraid.android` package (`ComRaid`, `ComRaidDiagnostics`, the models, listeners
and exceptions), plus the manifest service `com.comraid.android.internal.ComraidMessagingService`.
Host apps declare that service by its fully qualified name, so it stays public, open and in that
package.

Everything else is internal and may change in any release. That includes everything in
`com.comraid.android.internal` other than `ComraidMessagingService`, and the activities and receivers
named in the library manifest (they are implementation details).

## How it is enforced

The committed dump `comraid/api/comraid.api` lists the exact public binary API.
`./gradlew check` runs `apiCheck` and fails when the code and the dump differ.

After an intended, backward compatible change, run `./gradlew :comraid:apiDump` and commit the updated
dump together with the change. A changed dump is the signal for the reviewer to ask whether the change
is compatible.

## Versioning

Semantic versioning. Before 1.0, a minor release (`0.x`) may remove deprecated API. From 1.0, only a
major release may.

## Deprecation

1. Mark the old member `@Deprecated("why", ReplaceWith("replacement"))`.
2. Keep it working, with identical behaviour, for at least one minor release.
3. Remove it only in a later release and list it in the changelog.

## Adding things without breaking hosts

- **Methods:** add new methods or new default parameters. Never change what an existing one does.
- **Errors:** `ComRaidException` is deliberately not `sealed`, and its constructor is internal, so only
  the SDK creates instances. New kinds can be added in a minor release. Hosts must end a `when` over
  a `ComRaidException` with an `else` branch (`ApiExtensibilityTest` pins this).
- **Configuration:** `ComRaidConfiguration` has no `copy()` or `componentN()` functions. Build it with
  named arguments or `ComRaidConfiguration.Builder`, and use `toBuilder()` to derive a changed copy.
  New options are added with a default value, so existing construction code keeps compiling.
- **Other models** (for example `DeviceProperties`): construct them with named arguments and do not
  rely on positional order. Use `DeviceProperties.extras` for values the SDK does not model yet.
- **Diagnostics:** the data the SDK reports about its own health, and the controls hosts have over it
  (consent, log level, failure listener), are described in the README Diagnostics section. Adding a
  new operation or error class does not change the public API.

## Before a release

- `./gradlew :comraid:testDebugUnitTest :comraid:check` passes (this includes `apiCheck`).
- The version comes from one place, `comraidVersion` in `gradle.properties`. It feeds the Maven version, `BuildConfig.SDK_VERSION` and the HTTP headers.
- Any intended public change shows up in the `comraid.api` diff and is mentioned in the release notes.
