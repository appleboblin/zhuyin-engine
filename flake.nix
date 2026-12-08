{
  description = "Zhuyin (Bopomofo) engine for the owner's keyboard";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  };

  outputs = { self, nixpkgs }:
    let
      system = "x86_64-linux";

      pkgs = import nixpkgs {
        inherit system;
        config = {
          allowUnfree = true;
          android_sdk.accept_license = true;
        };
      };

      # Keep these in sync with android/build.gradle.kts:
      #   compileSdk 37
      #   build tools 36.0.0 (AGP 9.1.1's default)
      androidComposition = pkgs.androidenv.composeAndroidPackages {
        platformVersions = [ "37" ];
        buildToolsVersions = [ "36.0.0" ];
        includeEmulator = false;
        includeSystemImages = false;
        includeSources = false;
      };

      androidSdk = androidComposition.androidsdk;
      jdk = pkgs.jdk17;
    in
    {
      devShells.${system}.default = pkgs.mkShell {
        name = "zhuyin-engine";

        packages = [
          androidSdk
          androidComposition.platform-tools
          jdk
          pkgs.git
        ];

        JAVA_HOME = jdk.home;

        ANDROID_HOME = "${androidSdk}/libexec/android-sdk";
        ANDROID_SDK_ROOT = "${androidSdk}/libexec/android-sdk";

        shellHook = ''
          if [ ! -f local.properties ]; then
            echo "sdk.dir=$ANDROID_HOME" > local.properties
          fi
        '';
      };
    };
}
