# Release tags and changelogs

Use the Minecraft version suffix of the branch being released.

| Tag | CurseForge type | Mod version | GitHub Release |
| --- | --- | --- | --- |
| `v1.4.0-1.12.2` | Release | `1.4.0` | Release |
| `v1.4.0-alpha.1-1.12.2` | Alpha | `1.4.0-alpha.1` | Pre-release |
| `v1.4.0-beta.2-1.12.2` | Beta | `1.4.0-beta.2` | Pre-release |

The numeric suffix is optional. Use increasing numbers for successive alpha or beta builds of the same version. CI builds the triggering tag even if several tags point to one commit. Tagged builds determine the CurseForge type from the tag. The Gradle property `release_type` serves as the fallback for untagged builds.

## Custom changelog

Before tagging, include a Markdown file in the release commit. For example, create `changelogs/v1.4.0-beta.2-1.12.2.md` for the beta tag above. The workflow uses the first available source in this order.

1. `changelogs/<full-tag>.md`
2. `CHANGELOG.md` at the repository root
3. Automatically generated GitHub Release notes

The selected custom file supplies both the GitHub Release description and the CurseForge changelog. The generated notes are copied from the GitHub Release to CurseForge.

For a manual Gradle publication, `-Pcurseforge_changelog_file=path/to/notes.md` overrides the repository defaults. The specified file must exist. The following metadata tasks can be run without uploading anything.

```sh
./gradlew -q printModVersion
./gradlew -q printReleaseType
```
