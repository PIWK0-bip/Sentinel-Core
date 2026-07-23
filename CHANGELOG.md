name: Release

on:
  release:
    types:
      - published

permissions:
  contents: write

jobs:
  publish-artifact:
    name: Attach plugin artifact
    runs-on: ubuntu-latest
    steps:
      - name: Check out repository
        uses: actions/checkout@v4

      - name: Set up Java 21
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: "21"
          cache: maven

      - name: Package plugin
        run: mvn --batch-mode --update-snapshots package

      - name: Upload release artifact
        env:
          GH_TOKEN: ${{ github.token }}
        run: gh release upload "${{ github.event.release.tag_name }}" target/sentinel-core-*.jar --clobber