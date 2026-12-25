{
  description = "Rob's personal website";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    flake-utils.url = "github:numtide/flake-utils";
  };

  outputs = { self, nixpkgs, flake-utils }:
    flake-utils.lib.eachDefaultSystem (system:
      let
        pkgs = nixpkgs.legacyPackages.${system};

        projectName = "website";
        version = "0.1.0";

      in
      {
        packages.default = pkgs.stdenv.mkDerivation {
          pname = projectName;
          inherit version;
          src = ./.;

          nativeBuildInputs = [
            pkgs.babashka
            pkgs.pandoc
            pkgs.libwebp
          ];

          buildPhase = ''
            runHook preBuild
            export HOME=$TMPDIR
            export LANG=C.UTF-8
            bb build.clj
            runHook postBuild
          '';

          installPhase = ''
            runHook preInstall
            mkdir -p $out
            cp -r dist/* $out/
            runHook postInstall
          '';
        };

        devShells.default = pkgs.mkShell {
          buildInputs = [
            pkgs.babashka
            pkgs.pandoc
            pkgs.libwebp
            pkgs.python3
          ];
        };
      });
}
