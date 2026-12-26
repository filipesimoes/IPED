#!/bin/bash
# ==============================================================================
# Script de Inicialização para Contêineres LXC (Ubuntu 26.04 LTS - Resolute)
# IPED Digital Forensic Tool
# ==============================================================================
# Este script configura o ambiente Linux, instala todas as dependências,
# compila as ferramentas nativas necessárias e configura os perfis do IPED.
# ==============================================================================

set -euo pipefail

# --- Configurações de Ambiente (Não Interativo) ---
export DEBIAN_FRONTEND=noninteractive
export TZ="America/Sao_Paulo"
export LANG="C.UTF-8"
export LC_ALL="C.UTF-8"
export JAVA_HOME="/usr/lib/jvm/bellsoft-java25-full-amd64"
export IPED_VENV="/opt/IPED/venv"
export FORCE_REBUILD="${FORCE_REBUILD:-0}"
export FORCE_REINSTALL="${FORCE_REINSTALL:-0}"

# --- Funções Auxiliares ---
log_info() {
    echo -e "\e[32m[INFO]\e[0m $1"
}

log_warn() {
    echo -e "\e[33m[WARN]\e[0m $1"
}

log_error() {
    echo -e "\e[31m[ERROR]\e[0m $1" >&2
}

# Define ou atualiza chave = valor em arquivos .txt de forma idempotente
set_prop() {
    local file="$1"
    local key="$2"
    local value="$3"
    mkdir -p "$(dirname "$file")"
    touch "$file"
    if grep -qE "^[[:space:]]*#?[[:space:]]*${key}[[:space:]]*=" "$file"; then
        sed -i -E "s|^[[:space:]]*#?[[:space:]]*${key}[[:space:]]*=.*|${key} = ${value}|" "$file"
    else
        echo "${key} = ${value}" >> "$file"
    fi
}

PKGTMPDIR=$(mktemp -d -t iped-setup-XXXXXX)
cleanup() {
    rm -rf "$PKGTMPDIR"
}
trap cleanup EXIT

log_info "Iniciando a configuração do contêiner LXC..."

# ==============================================================================
# FASE 1: Ferramentas do Sistema e Repositórios APT
# ==============================================================================
log_info "Instalando ferramentas essenciais do sistema..."
apt-get update && apt-get install -y \
    curl \
    wget \
    gnupg \
    apt-utils \
    jq \
    ca-certificates

log_info "Atualizando certificados locais de segurança..."
update-ca-certificates

# BellSoft Java JDK (Liberica 25 Full com JavaFX)
log_info "Configurando repositório BellSoft Java JDK..."
mkdir -p /etc/apt/keyrings
if [ ! -s /etc/apt/keyrings/bellsoft.gpg ]; then
    curl -fsSL --retry 3 --retry-delay 2 https://download.bell-sw.com/pki/GPG-KEY-bellsoft -o "$PKGTMPDIR/bellsoft.asc"
    gpg --dearmor --yes -o /etc/apt/keyrings/bellsoft.gpg "$PKGTMPDIR/bellsoft.asc"
else
    log_info "Chave GPG do BellSoft já existe em /etc/apt/keyrings/bellsoft.gpg."
fi
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/bellsoft.gpg] https://apt.bell-sw.com/ stable main" > /etc/apt/sources.list.d/bellsoft.list

# ==============================================================================
# FASE 2: Instalação de Dependências APT (Ubuntu 26.04 - Resolute)
# ==============================================================================
log_info "Instalando dependências do sistema via APT..."
apt-get update && apt-get install -y \
    git build-essential autoconf automake autopoint libtool pkg-config gettext flex byacc ant ant-optional cmake patch unzip \
    zlib1g-dev libncurses-dev libcurl4-openssl-dev libexpat1-dev libreadline-dev libssl-dev libsqlite3-dev libbz2-dev \
    imagemagick fonts-urw-base35 libatomic1 vim less sudo sed libparse-win32registry-perl \
    tesseract-ocr tesseract-ocr-osd tesseract-ocr-por tesseract-ocr-eng tesseract-ocr-deu tesseract-ocr-fra tesseract-ocr-ita \
    graphviz bellsoft-java25-full mplayer rifiuti2 \
    python3 python3-venv python3-dev

# ==============================================================================
# FASE 3: Ambiente Virtual Python (PEP 668) e Dependências
# ==============================================================================
mkdir -p /opt/IPED
if [ ! -x "$IPED_VENV/bin/python" ]; then
    log_info "Criando ambiente virtual Python em ${IPED_VENV}..."
    python3 -m venv "$IPED_VENV"
else
    log_info "Ambiente virtual Python já existe em ${IPED_VENV}."
fi

log_info "Atualizando pip, setuptools e wheel no venv..."
"$IPED_VENV/bin/python" -m pip install --upgrade pip setuptools wheel

log_info "Instalando dlib..."
"$IPED_VENV/bin/python" -m pip install dlib

log_info "Instalando pacotes Python adicionais (Jep, Numpy, face_recognition, OpenCV)..."
"$IPED_VENV/bin/python" -m pip install jep==4.4.0 numpy face_recognition opencv-python

# Localiza site-packages e biblioteca nativa do JEP no venv
PYTHON_SITE_PACKAGES=$("$IPED_VENV/bin/python" -c 'import sysconfig; print(sysconfig.get_paths()["purelib"])')
JEP_DIR=$("$IPED_VENV/bin/python" -c 'import importlib.util; print(importlib.util.find_spec("jep").submodule_search_locations[0])')
export PYTHONPATH="$PYTHON_SITE_PACKAGES"
export LD_LIBRARY_PATH="/usr/lib:${JEP_DIR}"

log_info "Persistindo variáveis de ambiente do IPED em /etc/profile.d/iped.sh e ldconfig..."
cat <<EOF > /etc/profile.d/iped.sh
export JAVA_HOME="${JAVA_HOME}"
export IPED_VENV="${IPED_VENV}"
export PATH="${IPED_VENV}/bin:\$PATH"
export PYTHONPATH="${PYTHON_SITE_PACKAGES}"
export LD_LIBRARY_PATH="/usr/lib:${JEP_DIR}\${LD_LIBRARY_PATH:+:\$LD_LIBRARY_PATH}"
EOF
chmod 644 /etc/profile.d/iped.sh
echo "$JEP_DIR" > /etc/ld.so.conf.d/iped-jep.conf
ldconfig

# ==============================================================================
# FASE 4: Compilação e Instalação de Ferramentas Nativas
# ==============================================================================
cd "$PKGTMPDIR"

# Função auxiliar para clonar e compilar as bibliotecas libyal de forma limpa e idempotente
build_libyal() {
    local lib="$1"
    if [ "$FORCE_REBUILD" != "1" ] && pkg-config --exists "$lib" 2>/dev/null; then
        log_info "Biblioteca libyal '${lib}' já instalada. Pulando compilação (use FORCE_REBUILD=1 para recompilar)."
        return 0
    fi
    log_info "Compilando biblioteca libyal: ${lib}..."
    rm -rf "$lib"
    git clone "https://github.com/libyal/${lib}"
    (
        cd "$lib"
        ./synclibs.sh
        ./autogen.sh
        ./configure --prefix=/usr
        make -j"$(nproc)"
        make install
    )
    rm -rf "$lib"
}

# Itera sobre todas as bibliotecas forenses do libyal necessárias
for lib in libbfio libvslvm libvmdk libvhdi libewf libagdb libevtx libevt libscca libesedb libpff libmsiecf; do
    build_libyal "$lib"
done

# Compilação da AFFLIBv3 (Suporte ao formato forense AFF)
if [ "$FORCE_REBUILD" != "1" ] && command -v affinfo >/dev/null 2>&1; then
    log_info "AFFLIBv3 já instalada. Pulando compilação (use FORCE_REBUILD=1 para recompilar)."
else
    log_info "Compilando AFFLIBv3..."
    rm -rf AFFLIBv3
    git clone -b v3.7.20 https://github.com/sshock/AFFLIBv3
    (
        cd AFFLIBv3
        ./bootstrap.sh
        ./configure --prefix=/usr
        make -j"$(nproc)"
        make install
    )
    rm -rf AFFLIBv3
fi

# Compilação do Sleuthkit 4.15.0 (branch com patches do IPED, compatível com GCC 15 e libewf)
if [ "$FORCE_REBUILD" != "1" ] && [ -f /usr/share/java/sleuthkit-4.15.0.jar ] && command -v fls >/dev/null 2>&1; then
    log_info "Sleuthkit 4.15.0 já instalado. Pulando compilação (use FORCE_REBUILD=1 para recompilar)."
else
    log_info "Compilando Sleuthkit 4.15.0..."
    rm -rf sleuthkit
    git clone --depth 1 -b 4.15.0_iped_patch https://github.com/sepinf-inc/sleuthkit
    (
        cd sleuthkit
        ./bootstrap
        CFLAGS="-O2 -g -std=gnu17" ./configure --prefix=/usr/ --enable-java
        make -j"$(nproc)"
        make install
    )
    rm -rf sleuthkit
fi

# Atualiza o cache do linker dinâmico após compilar as bibliotecas nativas
ldconfig

# ==============================================================================
# FASE 5: Instalação e Configuração do IPED
# ==============================================================================
# Configurações do repositório/release
export IPED_REPO_OWNER="${IPED_REPO_OWNER:-filipesimoes}"
export IPED_RELEASE_VERSION="${IPED_RELEASE_VERSION:-4.4.0-forked-1.4.0}"
export IPED_RELEASE_FILE="${IPED_RELEASE_FILE:-iped-${IPED_RELEASE_VERSION}.tar.gz}"

mkdir -p /opt/IPED && cd /opt/IPED
TARGET_VERSION_DIR="/opt/IPED/iped-${IPED_RELEASE_VERSION}"

if [ "$FORCE_REINSTALL" != "1" ] && [ -d "$TARGET_VERSION_DIR" ]; then
    log_info "IPED ${IPED_RELEASE_VERSION} já extraído em ${TARGET_VERSION_DIR}. Reaplicando configurações (use FORCE_REINSTALL=1 para baixar novamente)."
else
    log_info "Baixando release do IPED de ${IPED_REPO_OWNER}/${IPED_RELEASE_VERSION}..."
    curl -fsSL "https://github.com/${IPED_REPO_OWNER}/IPED/releases/download/${IPED_RELEASE_VERSION}/${IPED_RELEASE_FILE}" --output "$PKGTMPDIR/iped_release"

    rm -rf "$TARGET_VERSION_DIR"
    log_info "Extraindo o pacote do IPED..."
    if [[ "$IPED_RELEASE_FILE" == *.zip ]]; then
        unzip -o "$PKGTMPDIR/iped_release"
    elif [[ "$IPED_RELEASE_FILE" == *.tar.gz ]]; then
        tar -zxvf "$PKGTMPDIR/iped_release"
    else
        log_error "Erro: Formato de arquivo desconhecido para $IPED_RELEASE_FILE"
        exit 1
    fi
fi

# Cria ou atualiza link simbólico geral para a pasta da versão extraída
ln -sfn "iped-${IPED_RELEASE_VERSION}" /opt/IPED/iped
cd /opt/IPED/iped

# --- Configurações Básicas em LocalConfig.txt ---
log_info "Aplicando configurações locais no LocalConfig.txt..."
set_prop LocalConfig.txt locale "pt-BR"
set_prop LocalConfig.txt indexTemp "/mnt/ipedtmp"
set_prop LocalConfig.txt indexTempOnSSD "true"
set_prop LocalConfig.txt outputOnSSD "false"
set_prop LocalConfig.txt numThreads "8"
set_prop LocalConfig.txt hashesDB "/mnt/hashesdb/iped-hashes.db"
set_prop LocalConfig.txt tskJarPath "/usr/share/java/sleuthkit-4.15.0.jar"

# --- Configurações Regionais do Gráfico ---
sed -i -E 's|"phone-region"[[:space:]]*:[[:space:]]*"[^"]*"|"phone-region":"BR"|' conf/GraphConfig.json

# --- Perfil: fastrobust ---
log_info "Configurando o perfil 'fastrobust'..."
rm -rf profiles/fastrobust
cp -r profiles/forensic profiles/fastrobust
set_prop profiles/fastrobust/conf/ParsingTaskConfig.txt parseUnknownFiles "false"
set_prop profiles/fastrobust/conf/ParsingTaskConfig.txt enableExternalParsing "true"
set_prop profiles/fastrobust/conf/HashDBLookupConfig.txt excludeKnown "true"
set_prop profiles/fastrobust/conf/FileSystemConfig.txt robustImageReading "true"
set_prop profiles/fastrobust/IPEDConfig.txt enableCarving "false"

# --- Perfil: pedorobust ---
log_info "Configurando o perfil 'pedorobust'..."
rm -rf profiles/pedorobust
cp -r profiles/pedo profiles/pedorobust
set_prop profiles/pedorobust/conf/HashDBLookupConfig.txt excludeKnown "true"
set_prop profiles/pedorobust/conf/FileSystemConfig.txt robustImageReading "true"
set_prop profiles/pedorobust/conf/ParsingTaskConfig.txt enableExternalParsing "true"

# --- Perfil: ocr ---
log_info "Configurando o perfil 'ocr'..."
rm -rf profiles/ocr
cp -r profiles/pedo profiles/ocr
set_prop profiles/ocr/conf/HashDBLookupConfig.txt excludeKnown "true"
set_prop profiles/ocr/IPEDConfig.txt enableOCR "true"

# Substituição do JAR JEP (Java Embedded Python) para evitar falhas JNI
log_info "Instalando jar correto do JEP..."
JEP_JAR_SRC=$(find "$JEP_DIR" -maxdepth 1 -name "jep-*.jar" -print -quit)
JEP_JAR_IN_LIB=$(find lib/ -name "jep-*.jar" -print -quit)
if [ -n "$JEP_JAR_SRC" ]; then
    cp "$JEP_JAR_SRC" "${JEP_JAR_IN_LIB:-lib/jep-4.0.3.jar}"
else
    log_warn "JAR do JEP não encontrado em ${JEP_DIR}."
fi

# ==============================================================================
# FASE 6: Login Automático no Console da UI do Proxmox
# ==============================================================================
log_info "Configurando login automático (root) no console do Proxmox..."
mkdir -p /etc/systemd/system/console-getty.service.d
cat <<'EOF' > /etc/systemd/system/console-getty.service.d/override.conf
[Service]
ExecStart=
ExecStart=-/sbin/agetty --autologin root --noclear --keep-baud 115200,57600,38400,9600 - ${TERM}
EOF

mkdir -p /etc/systemd/system/container-getty@1.service.d
cat <<'EOF' > /etc/systemd/system/container-getty@1.service.d/override.conf
[Service]
ExecStart=
ExecStart=-/sbin/agetty --autologin root --noclear - ${TERM}
EOF

mkdir -p /etc/systemd/system/getty@tty1.service.d
cat <<'EOF' > /etc/systemd/system/getty@tty1.service.d/override.conf
[Service]
ExecStart=
ExecStart=-/sbin/agetty --autologin root --noclear %I $TERM
EOF

if [ -d /run/systemd/system ]; then
    systemctl daemon-reload || true
fi

# ==============================================================================
# FASE 7: Limpeza e Finalização
# ==============================================================================
log_info "Limpando cache do APT..."
apt-get clean && rm -rf /var/lib/apt/lists/*

log_info "Instalação concluída com sucesso."