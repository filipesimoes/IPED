#!/bin/bash
# ==============================================================================
# Script de Inicialização para Contêineres LXC (Ubuntu 26.04 LTS - Resolute)
# IPED Digital Forensic Tool
# ==============================================================================
# Este script configura o ambiente Linux, instala todas as dependências,
# compila as ferramentas nativas necessárias e configura os perfis do IPED.
# ==============================================================================

set -e

# --- Configurações de Ambiente (Não Interativo) ---
export DEBIAN_FRONTEND=noninteractive
export TZ="America/Sao_Paulo"
export LANG="C.UTF-8"
export LC_ALL="C.UTF-8"
export JAVA_HOME="/usr/lib/jvm/bellsoft-java25-full-amd64"
export IPED_VENV="/opt/IPED/venv"

# --- Funções Auxiliares de Log ---
log_info() {
    echo -e "\e[32m[INFO]\e[0m $1"
}

log_warn() {
    echo -e "\e[33m[WARN]\e[0m $1"
}

log_error() {
    echo -e "\e[31m[ERROR]\e[0m $1" >&2
}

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
wget -q -O - https://download.bell-sw.com/pki/GPG-KEY-bellsoft | gpg --dearmor --yes -o /etc/apt/keyrings/bellsoft.gpg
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
log_info "Criando ambiente virtual Python em ${IPED_VENV}..."
mkdir -p /opt/IPED
python3 -m venv "$IPED_VENV"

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
# Criação do diretório temporário para compilação
export PKGTMPDIR=/tmp/pkgs
mkdir -p "$PKGTMPDIR" && cd "$PKGTMPDIR"

# Função auxiliar para clonar e compilar as bibliotecas libyal de forma limpa
build_libyal() {
    local lib="$1"
    log_info "Compilando biblioteca libyal: ${lib}..."
    git clone "https://github.com/libyal/${lib}"
    (
        cd "$lib"
        ./synclibs.sh
        ./autogen.sh
        ./configure --prefix=/usr
        make -j$(nproc)
        make install
    )
}

# Itera sobre todas as bibliotecas forenses do libyal necessárias
for lib in libbfio libvslvm libvmdk libvhdi libewf libagdb libevtx libevt libscca libesedb libpff libmsiecf; do
    build_libyal "$lib"
done

# Compilação da AFFLIBv3 (Suporte ao formato forense AFF)
log_info "Compilando AFFLIBv3..."
git clone -b v3.7.20 https://github.com/sshock/AFFLIBv3
(
    cd AFFLIBv3
    ./bootstrap.sh
    ./configure --prefix=/usr
    make -j$(nproc)
    make install
)

# Compilação do Sleuthkit com patch de compatibilidade com a libewf
log_info "Compilando Sleuthkit..."
git clone -b 4.12.0_iped_patch https://github.com/sepinf-inc/sleuthkit
curl -L https://raw.githubusercontent.com/iped-docker/iped/master/resources/ewf.cpp.patch --output ewf.cpp.patch
(
    cd sleuthkit
    patch tsk/img/ewf.cpp < ../ewf.cpp.patch
    ./bootstrap
    ./configure --prefix=/usr/ --enable-java
    make -j$(nproc)
    make install
)

# Atualiza o cache do linker dinâmico após compilar as bibliotecas nativas
ldconfig

# ==============================================================================
# FASE 5: Instalação e Configuração do IPED
# ==============================================================================
# Configurações do repositório/release
export IPED_REPO_OWNER="${IPED_REPO_OWNER:-filipesimoes}"
export IPED_RELEASE_VERSION="${IPED_RELEASE_VERSION:-4.4.0-forked-1.4.0}"
export IPED_RELEASE_FILE="${IPED_RELEASE_FILE:-iped-${IPED_RELEASE_VERSION}.tar.gz}"

log_info "Baixando release do IPED de ${IPED_REPO_OWNER}/${IPED_RELEASE_VERSION}..."
mkdir -p /opt/IPED/ && cd /opt/IPED/

curl -L "https://github.com/${IPED_REPO_OWNER}/IPED/releases/download/${IPED_RELEASE_VERSION}/${IPED_RELEASE_FILE}" --output "$PKGTMPDIR/iped_release"

log_info "Extraindo o pacote do IPED..."
if [[ "$IPED_RELEASE_FILE" == *.zip ]]; then
    unzip "$PKGTMPDIR/iped_release"
elif [[ "$IPED_RELEASE_FILE" == *.tar.gz ]]; then
    tar -zxvf "$PKGTMPDIR/iped_release"
else
    log_error "Erro: Formato de arquivo desconhecido para $IPED_RELEASE_FILE"
    exit 1
fi

# Cria link simbólico geral para a pasta da versão extraída
ln -sfn "iped-${IPED_RELEASE_VERSION}" iped
cd iped

# --- Configurações Básicas em LocalConfig.txt ---
log_info "Aplicando configurações locais no LocalConfig.txt..."
sed -i -e "s/locale =.*/locale = pt-BR/" LocalConfig.txt
sed -i -e "s/indexTemp =.*/indexTemp = \/mnt\/ipedtmp/" LocalConfig.txt
sed -i -e "s/indexTempOnSSD =.*/indexTempOnSSD = true/" LocalConfig.txt
sed -i -e "s/outputOnSSD =.*/outputOnSSD = false/" LocalConfig.txt
sed -i -e "s/numThreads =.*/numThreads = 8/" LocalConfig.txt
sed -i -e "s/#hashesDB =.*/hashesDB = \/mnt\/hashesdb\/iped-hashes.db/" LocalConfig.txt
sed -i -e "s/#tskJarPath =.*/tskJarPath = \/usr\/share\/java\/sleuthkit-4.12.0.jar/" LocalConfig.txt

# --- Configurações Regionais do Gráfico ---
sed -i -e "s/\"phone-region\":.*/\"phone-region\":\"BR\",/" conf/GraphConfig.json

# --- Perfil: fastrobust ---
log_info "Configurando o perfil 'fastrobust'..."
cp -r profiles/forensic profiles/fastrobust
echo "parseUnknownFiles = false" >> profiles/fastrobust/conf/ParsingTaskConfig.txt
echo "excludeKnown = true" >> profiles/fastrobust/conf/HashDBLookupConfig.txt
echo "robustImageReading = true" >> profiles/fastrobust/conf/FileSystemConfig.txt
echo "enableExternalParsing = true" >> profiles/fastrobust/conf/ParsingTaskConfig.txt
sed -i -e "s/enableCarving = true/enableCarving = false/" profiles/fastrobust/IPEDConfig.txt

# --- Perfil: pedorobust ---
log_info "Configurando o perfil 'pedorobust'..."
cp -r profiles/pedo profiles/pedorobust
echo "excludeKnown = true" >> profiles/pedorobust/conf/HashDBLookupConfig.txt
echo "robustImageReading = true" >> profiles/pedorobust/conf/FileSystemConfig.txt
echo "enableExternalParsing = true" >> profiles/pedorobust/conf/ParsingTaskConfig.txt

# --- Perfil: ocr ---
log_info "Configurando o perfil 'ocr'..."
cp -r profiles/pedo profiles/ocr
echo "excludeKnown = true" >> profiles/ocr/conf/HashDBLookupConfig.txt
echo "enableOCR = true" >> profiles/ocr/IPEDConfig.txt

# Substituição do JAR JEP (Java Embedded Python) para evitar falhas JNI
log_info "Instalando jar correto do JEP..."
JEP_JAR_SRC=$(find "$JEP_DIR" -maxdepth 1 -name "jep-*.jar" | head -n 1)
JEP_JAR_IN_LIB=$(find lib/ -name "jep-*.jar" | head -n 1)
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
log_info "Limpando arquivos temporários e cache do APT..."
rm -rfv "${PKGTMPDIR:?}"/* && apt-get clean && rm -rfv /var/lib/apt/lists/*

log_info "Instalação concluída com sucesso."