# RackTrail for NetBox — interface

O app antes se chamava **NetBox Field Companion**.

Compatível com NetBox. NetBox é uma marca registrada da NetBox Labs, Inc. RackTrail é um aplicativo independente e não é afiliado, patrocinado nem endossado pela NetBox Labs.

App Android (Kotlin + Jetpack Compose) para técnicos de campo localizarem dispositivos, racks, cabos e pontos nas plantas do NetBox. Esta entrega é **a interface completa com dados de exemplo**. Falta ligar ao NetBox, ao plugin netbox-map e ao armazenamento offline.

Referências: `RFC-NetBox-Field-Companion.md` (v0.2) e o protótipo clicável em HTML (mesmo fluxo e mesmos dados).

> **Estado:** os fontes Kotlin compilam (Kotlin 2.1.0 + Compose) e os testes de `:core` passam. O APK completo e o lint ainda precisam rodar numa máquina x86 ou no CI.

---

## 1. Como abrir

1. Android Studio Meerkat 2024.3.1 Patch 1 ou mais novo, JDK 17, Android SDK 36.
2. *File › Open* → pasta do projeto. O Studio usa o Gradle 8.11.1 do wrapper.
3. Pelo terminal: `./gradlew :core:test :app:assembleDebug :app:lintDebug`.
4. Rode no emulador ou no aparelho. O app abre na aba **Find** com dados de exemplo.

Versões (em `gradle/libs.versions.toml`): AGP 8.9.1, Kotlin 2.1.0, Compose BOM 2024.12.01, Navigation 2.8.5, Coroutines 1.9.0. Armazenamento local: Room 2.6.1 (KSP 2.1.0-1.0.29), SQLCipher `sqlcipher-android` 4.13.0, androidx.sqlite 2.4.0, WorkManager 2.10.5. Testes instrumentados: androidx.test runner 1.6.2 e ext-junit 1.2.1.

### Módulos
- `:core`: Kotlin puro. Contrato `FieldRepository`, modelos e repositório de exemplo, com testes (`./gradlew :core:test`). Roda em qualquer JVM, inclusive em máquinas ARM, onde o AAPT2 do Android não roda.
- `:app`: telas Compose. Depende de `:core`.

### CI
`.github/workflows/android.yml` roda testes de unidade, build debug e lint em cada pull request e em push na `main`.

## 2. Estrutura

```
core/src/main/kotlin/br/com/fieldcompanion/
├── data/
│   ├── FieldRepository.kt          # ★ contrato que o dev implementa
│   ├── model/Models.kt             # modelos de UI (espelham NetBox dcim + netbox-map)
│   ├── local/                      # LocalStore, SiteSnapshot, InMemoryLocalStore, SnapshotIndex
│   └── fake/                       # dados de exemplo e repositório de exemplo (usa o LocalStore)
core/src/testFixtures/kotlin/…/local/LocalStoreContractTest.kt   # cenários que todo LocalStore passa
app/src/main/java/br/com/fieldcompanion/
├── FieldCompanionApp.kt            # monta o repositório: dados de exemplo + RoomLocalStore + WorkManager
├── MainActivity.kt                 # usa o repositório do FieldCompanionApp
├── store/                          # RoomLocalStore (Room + SQLCipher), DAO, entidades, DatabaseKey (Keystore)
├── work/SiteDownloadWorker.kt      # download de site pelo WorkManager
└── ui/
    ├── FieldApp.kt                 # navegação, barra superior, abas, snackbar
    ├── Load.kt, Format.kt          # estado de carregamento, formatação (U40, "Today 14:32")
    ├── theme/Theme.kt              # cores e tipografia (tema escuro de campo)
    ├── components/Components.kt    # botões, busca, filtros, cartões, estados vazios
    └── screens/                    # Find, Device, Trace, Racks/Rack, Maps, WorkList
```

As telas só conversam com `FieldRepository` (via `LocalRepository`). Para trocar os dados de exemplo pelos reais, basta implementar a interface e trocar o repositório no `FieldCompanionApp`; o `RoomLocalStore` e o agendador do WorkManager continuam os mesmos.

## 3. Telas prontas × RFC

| Tela | O que faz | RFC |
|---|---|---|
| **Find** | Busca por nome, IP ou patrimônio, paginada (*Load more*); filtros de função e site; sites offline com hora da última sincronização; estados vazios distintos para online e offline | 6.1, FR-1, FR-2, FR-11, FR-12 |
| **Device** | Localização (rack/U, planta ou "não documentado"), *View rack*, *View on map*, adicionar à lista, interfaces; porta sem cabo = **Connection not documented** (tracejado âmbar) | 6.3, FR-4, FR-6 |
| **Cable trace** | Caminho ponta a ponta passando por patch panels, com etiqueta, tipo e cor de cada cabo | FR-5 |
| **Racks / Rack** | Racks por site, busca, elevação frontal clicável com destaque do dispositivo, ocupação %, cartão de download offline (baixar, atualizar, remover) | 6.2, FR-3, FR-10, §8.1 |
| **Maps** | Plantas do netbox-map: grade de tiles, racks com heatmap de ocupação, APs, tomadas (drop → porta do patch panel), links entre andares, itens planejados; zoom com pinça, arrastar, tocar para selecionar, **tela cheia imersiva**; lista acessível dos itens | extensão do RFC |
| **My work list** | A verificar / verificado, remover com desfazer, progresso, aviso "Location unavailable offline" | 6.4, FR-7, FR-8, FR-13 |

No build debug, o botão **Use sample data** abre o inventário fictício e o indicador no topo permite simular a perda de conexão. Ver item 4.7.

## 4. O que o dev precisa construir

### 4.1 `NetBoxFieldRepository : FieldRepository` — pronto (`:netbox`)

O inventário é de leitura. O ping sob demanda (§4.8) e os anexos de foto (§4.9) são operações separadas (FR-9). Usar o cliente HTTPS e a autenticação da seção 4.3. Falhas viram `FieldError` (`core/.../FieldError.kt`): sem rede/timeout → `Offline`; HTTP 401/403 → `Unauthorized`; 404 → `NotFound`; 5xx ou resposta ilegível → `Server(status)`. Cada um tem um texto próprio na tela. "Nada encontrado" não é erro (`null` ou lista vazia). Mapeamento sugerido:

| Método | Endpoint |
|---|---|
| `searchDevices(query, filters, limit, offset)` → `Page(items, total, hasMore)` | `GET /api/dcim/devices/?q=&site_id=&role_id=&ordering=name&limit=&offset=` (nome, patrimônio e IP primário; `count` é o total). O IP é **uma segunda chamada**: `GET /api/ipam/ip-addresses/?q=` (prefixo do endereço) → `assigned_object.device` de interfaces `dcim.interface`, buscados por `id` com os mesmos filtros. Os resultados são unidos por id do dispositivo, **sem duplicar**: quem aparece pelos dois caminhos fica entre os achados por nome; os achados só por IP vêm depois, por nome, e entram no `total`. Busca vazia sem filtro devolve página vazia (a tela Find mostra um convite, nunca carrega o inventário inteiro) |
| `deviceRoles` | `GET /api/dcim/device-roles/` → `DeviceRole(id, slug, name)`. O filtro da busca usa a **função** (Router, Switch…), não o modelo (`device_type`) |
| `unplacedCount(siteId, roleSlug)` | `GET /api/dcim/devices/?site_id=&role=<slug>`, menos os que estão em rack ou têm tile em alguma planta |
| `deviceDetail` | `GET /api/dcim/devices/{id}/` + `GET /api/dcim/sites/{id}/` + `GET /api/dcim/{interfaces\|front-ports\|rear-ports}/?device_id=` (`cable`, `link_peers`, `connected_endpoints`). A altura (U) vem de `GET /api/dcim/device-types/?id=` (o dispositivo não tem `u_height`). `face` nula → **Face not documented** |
| `trace(portId, kind)` | Interface: `GET /api/dcim/interfaces/{id}/trace/` (lista de `[pontas, cabo, pontas]`). Front e rear ports **não têm `trace/` no NetBox 4.5** (`PassThroughPortMixin`): usam `GET /api/dcim/{front-ports\|rear-ports}/{id}/paths/` e o app mostra o primeiro caminho completo, desde a origem. A porta é identificada por id + tipo, não pelo nome |
| `racks`, `rackDetail` | `GET /api/dcim/racks/?site_id=`, `GET /api/dcim/racks/{id}/` + `GET /api/dcim/devices/?rack_id=` (a elevação vem das posições) |
| `floorPlans` | `GET /api/plugins/map/floorplans/`. Sem o plugin (404), a lista fica vazia, `mapPluginAvailable` vira `false` e a tela Maps explica que falta o netbox-map |
| `tiles` | `GET /api/plugins/map/floorplan-tiles/?floorplan_id=` |
| tile de um device/rack | Os filtros documentados do plugin não incluem `assigned_object_id`; filtrar no app a lista de tiles do site por `assigned_object_type` + `assigned_object_id` |
| `startDownload(siteId)` | Lê **todas as páginas** de `dcim/sites/{id}/`, `dcim/devices/?site_id=`, `dcim/device-types/?id=`, `dcim/racks/?site_id=`, `ipam/ip-addresses/?device_id=`, `plugins/map/floorplans/?site_id=` e `floorplan-tiles/?floorplan_id=`, monta o `SiteSnapshot`, valida e só então chama `replaceSite`. Qualquer falha no meio (offline, timeout, 401) deixa a cópia anterior e a hora dela |

- Paginação: sempre `limit`/`offset` sobre a URL base salva (o link `next` nunca é seguido), 100 objetos por página, `exclude=config_context` nas listas de dispositivos. Ids vão em lotes de 50 (`?id=`).
- Offline (`isOnline` falso) tudo vem do `LocalStore`, sob demanda: as listas usam leituras leves (`sites()`, `deviceRoles()`, `floorPlans()`, `searchDevices`) e as telas de um objeto leem só a cópia do site dele (`siteOf` + `site`), com cache das 2 últimas. Nenhum snapshot é carregado ao abrir o app.
- Nos resultados de busca online, `floorPlanName` fica vazio (exigiria ler os tiles de cada site); o detalhe do dispositivo mostra a planta.
- Erros: 401/403 → `Unauthorized`, 404 → `NotFound`, I/O ou timeout → `Offline`, outros → `Server(código)`; JSON ilegível → `Server()`. `CancellationException` é relançada. Nenhum token, cabeçalho ou corpo de resposta vai para log ou mensagem.
- Os jobs do WorkManager continuam levando só o id do site e a geração da sessão (§4.3).
- Testes: `./gradlew :netbox:test` roda `NetBoxFieldRepositoryTest` contra `FakeNetBox45` (MockWebServer com HTTPS local e JSON fictício no formato documentado do 4.5 e do netbox-map 0.12).

Campos do netbox-map já refletidos em `Models.kt`: `grid_width`, `grid_height`, `tile_size`, `background_image`, `x_position`, `y_position`, `width`, `height`, `tile_type`, `status`, `orientation`, `label`, `assigned_object_*`, `linked_floorplan`, `utilization`. O plugin 0.12.x exige NetBox 4.5+.

### 4.2 Offline (FR-10 a FR-13, §8.1) — pronto
O que fica no aparelho passa pela interface `LocalStore` (`core/.../data/local/LocalStore.kt`):

| Método | O que faz |
|---|---|
| `workList()` / `saveWorkList(items)` | Lista de trabalho na ordem salva, cada item com o `snapshot` |
| `downloads()` / `site(siteId)` | Sites baixados (com `syncedAt`) e o `SiteSnapshot` de um site |
| `replaceSite(snapshot)` | Troca a cópia do site **atomicamente**: ou grava a cópia inteira, ou (em qualquer erro, inclusive snapshot inválido) a anterior e a hora dela ficam |
| `removeSite(siteId)` | Apaga a cópia e as imagens de fundo do site; a lista de trabalho não muda |
| `searchDevices(query, filters, limit, offset)` | Busca offline por nome, patrimônio, IP primário ou IPs extras (`searchIps`), com filtros de função e site, paginada |
| `clearAll()` | Sair da conta: apaga lista, sites, imagens e a chave |

- `SiteSnapshot`: devices (com posição e patrimônio), IPs de busca, racks, plantas, tiles, caminho local da imagem de fundo e `syncedAt`. `validate()` recusa cópias inconsistentes antes de gravar.
- **`RoomLocalStore`** (`app/.../store/`): Room sobre SQLCipher (`SupportOpenHelperFactory`). `replaceSite` roda numa única transação SQLite. A senha do banco são 32 bytes aleatórios, cifrados com uma chave AES-GCM do Android Keystore (nunca sai do aparelho) e guardados em `noBackupFilesDir`. Nunca em código, log ou SharedPreferences. Se a chave do Keystore se perder, o banco ilegível é apagado e recriado.
- Chaves `(site_id, id)` em todas as tabelas do site: a cópia de cada site é independente. Um dispositivo que mudou de site no NetBox pode estar em duas cópias; a busca, o `siteOf` e as telas usam a mais recente, sem duplicar.
- Ao abrir, o banco é conferido (`PRAGMA quick_check`) dentro da recuperação; um arquivo ilegível com chave válida é recriado vazio, com o aviso único.
- Imagens de fundo das plantas em `filesDir/plan-backgrounds`; o caminho vai no snapshot.
- Backup: `allowBackup="false"`, `dataExtractionRules` e `fullBackupContent` excluem banco, arquivos e preferências do backup e da transferência entre aparelhos.
- Download e atualização com WorkManager: `startDownload(siteId)` (não é `suspend`) entrega o site ao `WorkManagerDownloadScheduler`, que cria um trabalho único por site (`KEEP`). O `SiteDownloadWorker` chama `runDownload` do repositório. O resultado sai em `downloadEvents` (`DownloadEvent.Completed`/`Failed`), que o `FieldApp` mostra no snackbar. O repositório só chama `replaceSite` com a cópia inteira; se falhar no meio, a anterior e a hora dela ficam.
- A lista de trabalho fica no banco local e continua funcionando mesmo se o site for removido: cada `WorkItem` guarda uma cópia (`snapshot`: nome, site, rack, posição/U) feita ao adicionar. `workListItems` pode não achar o dispositivo; a tela usa a cópia e mostra "Location unavailable offline".
- O `FakeFieldRepository` responde "online" com os dados de exemplo e offline a partir do `LocalStore`. O `NetBoxFieldRepository` (§4.1) baixa, monta o `SiteSnapshot` e chama `replaceSite`; as imagens de fundo ficam para a etapa 6 (§4.4).
- Testes: `LocalStoreContractTest` (test fixtures do `:core`) roda no `InMemoryLocalStore` (`./gradlew :core:test`) e no `RoomLocalStore` (`./gradlew :app:connectedDebugAndroidTest`, em emulador ou aparelho), junto com `RoomLocalStoreSecurityTest` (arquivo cifrado, chave fora do backup, reinício, rollback, `clearAll`).
- Falta baixar as imagens de fundo (o exemplo usa `Sketch`).

### 4.3 Credenciais e segurança (§10)

- No primeiro acesso, abra **Sign in** e preencha **NetBox URL**, **User name** e **Password** (conta criada no NetBox). O app pede ao NetBox um token para o aparelho (`POST /api/users/tokens/provision/`, vence em 90 dias, descrição `Field Companion - <modelo>`) e guarda só o token: a senha é enviada uma vez e não é salva, e nunca antes de o certificado ser aceito. O que o app pode fazer é o que o usuário pode no NetBox (por exemplo, só leitura). **Sign out** encerra a sessão local antes de tentar revogar o token que o app criou. Se a tentativa falhar, a revogação cifrada fica pendente e é retomada quando o app abrir de novo. Isso também vale quando o login falha depois de receber o token. Enquanto o token não estiver gravado para revogação nem confirmado como apagado pelo NetBox, a saída não termina: o app mantém o login cifrado e a sessão bloqueada, e **Clear local data** ou a próxima abertura tentam de novo. Um 404 no DELETE só conta como apagado quando é a resposta JSON do próprio NetBox (`{"detail": …}`); um 404 de proxy ou em HTML fica na fila. Se o login falhar e não der para guardar nem apagar o token, a tela avisa e pede para apagar no NetBox o token `Field Companion - <modelo>`. Limite: se a resposta do `POST` de provisionamento se perder (queda ou tempo esgotado depois de o NetBox criar o token), o app nunca recebeu o id nem o segredo e não consegue apagá-lo; o `POST` não é repetido, e o token vence em 90 dias ou pode ser apagado no NetBox. Girar a tela ou sair dela durante o login não envia um segundo pedido nem pula a espera após recusa. Um token colado à mão nunca é apagado. Depois de aceitar um certificado, digite a senha novamente. Se o NetBox recusar a autenticação, aguarde antes de tentar de novo. Para contas sem senha (SSO), **Use an API token instead** aceita um token pessoal. Neste modo, **Test connection** e **Save** exigem `GET /api/authentication-check/` (NetBox 4.5+) e consultam a versão e o plugin em `GET /api/status/`. O teste confirma a autenticação do token. As permissões de inventário serão verificadas ao consultar os endpoints correspondentes. O ícone de engrenagem abre **Settings**. A tela mascara o token e usa `FLAG_SECURE` para bloquear capturas. [Rotas oficiais do NetBox 4.5](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/netbox/urls.py#L49-L50)
- `:netbox` exige HTTPS e valida o certificado com as regras padrão do sistema. Se o sistema recusar o certificado (autoassinado, CA interna, outro nome), **Test connection** e **Save** mostram o aviso **Untrusted certificate** com emissor, validade e a impressão digital SHA-256 para conferir no servidor. **Trust and continue** fixa aquele certificado, byte a byte, só para aquela URL, e só aparece quando o certificado é do nome ou IP da URL; se for de outro nome, o aviso explica que ele não pode ser aceito. O SHA-256 vai cifrado junto com as credenciais. Com o pin salvo, todo handshake exige exatamente aquele certificado e o nome do host continua conferido: qualquer outro certificado, mesmo aceito pelo sistema, é recusado, as telas mostram offline e o aviso volta no teste. Sem pin vale a cadeia padrão do sistema. Certificado vencido não pode ser aceito. Trocar de URL descarta a exceção (`CertificateTrust`, `UntrustedCertificate`).
- Build de debug: `app/src/debug` aceita também CA instalada pelo usuário (`debug-overrides`), para testar com um NetBox local que use uma CA própria. O release confia só nas CAs do sistema e no certificado fixado.
- O cliente usa `Authorization: Token <token>` para v1 e `Authorization: Bearer nbt_<key>.<token>` para v2. As chamadas de inventário são somente leitura. A lista de permissões de `NetBoxClient.isAllowed` admite o POST do ping sob demanda (§4.8), o POST de anexo de foto (§4.9), o POST que cria o token do próprio aparelho no login com usuário e senha (`users/tokens/provision/`) e o DELETE desse mesmo token (`users/tokens/<id>/`, só o id que o app criou, inclusive quando a revogação está pendente). Sem redirecionamentos nem logging de conteúdo. O token salvo só vale para a URL base canônica. Outro destino exige um token novo. [Documentação oficial de autenticação](https://netboxlabs.com/docs/netbox/integrations/rest-api/#authenticating-to-the-api).
- URL e token são cifrados com AES-GCM no Android Keystore e gravados em `noBackupFilesDir`, com uma chave separada da usada para o banco. **Sign out** pede confirmação. O app registra a limpeza antes de cancelar os downloads no WorkManager e apagar credenciais, banco, chaves, imagens e lista de trabalho. Uma limpeza interrompida é retomada antes de abrir qualquer sessão. Trocar as credenciais pede confirmação e usa o mesmo mecanismo para limpar os dados da conta anterior. Se o cache real ficar sem credenciais recuperáveis, é preciso confirmar a limpeza antes de entrar com outra conta.
- Se a chave do banco sumir ou o arquivo não puder ser decifrado, o app descarta a cópia ilegível, recria o banco vazio e avisa uma vez.
- **Use sample data** está disponível só em debug. O inventário fictício usa armazenamento separado. Cada download guarda apenas o ID do site e um identificador aleatório da sessão no WorkManager. Trabalhos anteriores à mudança ou de outra sessão são recusados. A sessão NetBox lê o inventário pelo `NetBoxFieldRepository` (§4.1) e, offline, pelo inventário salvo.

### 4.4 Imagem de fundo da planta — pronto
- O download do site baixa o `background_image` de cada planta **com o token**, só por HTTPS no mesmo host e porta canônicos do NetBox salvo (qualquer outra URL é recusada antes de abrir conexão) e sem seguir redirecionamentos.
- Aceita PNG, JPEG ou WebP quando o `Content-Type` **e** a assinatura do arquivo concordam, até 10 MB (`Content-Length` e leitura limitados). SVG, HTML e tipos trocados são recusados.
- Cada arquivo é **cifrado** com AES-256-GCM (`AesGcmPlanImageCipher`, só `javax.crypto`) sob uma chave não exportável do Android Keystore (`PlanImageKey`, separada da chave do banco). O nonce é novo por arquivo e o site e o nome do arquivo entram como AAD: um arquivo trocado de nome ou de site não abre. Para desenhar, a imagem é decifrada para memória; nada em claro vai para o disco. No sign out a pasta e a chave são apagadas.
- Antes de gravar e de novo antes de decodificar (inclusive uma cópia antiga), o tamanho declarado no cabeçalho é conferido: no máximo 8192 px por lado e 40 MP.
- A gravação separa o antes e o depois do commit: antes, as imagens novas são apagadas; depois (ou se não dá para saber), só se nenhuma cópia salva se referir a elas. Na inicialização e antes de cada download, os arquivos são reconciliados com as referências do banco (sobras de `.part` e imagens nunca salvas são apagadas), sob a mesma exclusão mútua dos downloads, que passam a rodar um por vez.
- Na leitura, a imagem para no menor entre o limite da imagem e o saldo do orçamento, e todo byte lido é debitado, mesmo quando ela é recusada. O prazo da operação também limita o timeout de cada chamada, então vale durante a leitura do corpo.
- Grava em `DirectoryPlanImages` sobre a pasta de imagens do `RoomLocalStore` da sessão, excluída do backup e apagada com o site, no `clearAll` e no sign out. Cada download usa nomes novos; se a cópia não for salva, as imagens novas são apagadas e a cópia anterior mantém as suas.
- As imagens entram no mesmo orçamento da operação de download (requisições, bytes e duração), junto com as páginas JSON: várias imagens grandes não somam sem limite; ao estourar, o download falha e a cópia anterior fica.
- Imagem recusada ou ausente (404, outro host, tipo ou tamanho inválido) não derruba o download: a planta fica com a grade. Sem conexão ou token recusado, o download falha como antes.
- `MapsScreen` decodifica o arquivo fora da thread principal, com `inSampleSize` em potência de 2 (no máximo 2048 px no lado maior), e desenha escalado para `gridWidth × tileSize` por `gridHeight × tileSize`. Online, a planta usa o arquivo da cópia baixada; sem cópia, só a grade. Os dados de exemplo continuam com `PlanBackground.Sketch`.

### 4.5 Leitura de etiqueta pela câmera — pronto
- Botão **Scan** na busca. A permissão `CAMERA` é pedida só no toque; se for negada, aparece uma mensagem e a busca manual continua.
- CameraX 1.4.2 (`camera-camera2`, `camera-lifecycle`, `camera-view`) e ML Kit Barcode Scanning 17.3.0 **empacotado** (o modelo vai no APK, funciona offline e não baixa nada do Play Services).
- `LabelCode.interpret` (`:core`, com testes) transforma o código lido na busca: remove prefixo de simbologia (`]C1`…) e caracteres de controle e recusa links, códigos vazios e maiores que 64 caracteres. Os quadros só são analisados em memória: nada é gravado nem enviado além da busca.
- Online, a busca do NetBox (`q`) cobre patrimônio, serial e nome. Offline, a cópia baixada não guarda o serial: um serial só é achado online.

### 4.6 Fontes e textos
- Todos os textos visíveis estão em `res/values/strings.xml`, em inglês como no RFC. Nenhum texto fica fixo nas telas. Os rótulos de acessibilidade começam com `a11y_`; contagens usam `plurals`; os argumentos são numerados para permitir tradução (`values-pt-rBR`, se for preciso).
- Falta: adicionar Inter e JetBrains Mono em `res/font` e trocar `FieldFonts` em `Theme.kt`.
- No host ARM, `scripts/compile-check-arm.sh` gera um `R` substituto a partir de `res/` (o AAPT2 não roda aqui) só para checar os tipos; o `R` real vem do build Android.

### 4.7 Conexão

`ConnectivityMonitor` observa a rede padrão pelo `ConnectivityManager.NetworkCallback`. Na sessão NetBox, consulta `GET /api/status/` quando a rede muda e a cada 60 s enquanto o app está em primeiro plano. O indicador **Online · NetBox** acompanha a disponibilidade do NetBox pelo status. O toque no indicador para simular perda de conexão é exclusivo de debug.

Testes da JVM: `./gradlew :core:test :netbox:test`. No host ARM, `scripts/compile-check-arm.sh` também compila as fontes Kotlin do app em debug e release e as fontes de `androidTest`. Execute `./gradlew :app:connectedDebugAndroidTest` em emulador ou aparelho para verificar o armazenamento e o Keystore do Android.

### 4.8 Ping sob demanda (netbox-ping `ping-now`)

- No detalhe do dispositivo, cada IP tem um botão **Ping**, só online. Offline, ele fica desativado com uma explicação. Enquanto roda, mostra **Pinging…** e não aceita outro toque no mesmo IP; é uma tentativa por toque, sem repetição automática.
- O app chama `POST /api/plugins/netbox-ping/ping-results/ping-now/` com `{"ip_address": <ID do IP>}` (plugin netbox-ping, PR #43 do dono, ainda não publicado). O ping parte do **servidor NetBox ou do jump host**, nunca do celular, e a tela diz isso.
- Textos (RFC §9): **Ping response in X ms**, **No ping response** (com a ressalva de que rota, filtro ou política de ICMP também bloqueiam) e a hora da checagem. Nunca "device is down". O resultado não entra na cópia offline.
- **O POST grava no servidor**: cada ping atualiza o *Ping Result* do IP, acrescenta uma linha no *Ping History*, alimenta os alertas de subiu/caiu do plugin e, conforme a configuração do netbox-ping, pode sincronizar o nome DNS do IP. Só a cópia offline do celular fica sem o resultado.
- No máximo 2 pings em andamento por sessão (`MAX_PINGS_IN_FLIGHT`), porque cada um pode ocupar uma conexão por até 60 s; acima disso a tela pede para esperar. O estado de cada IP fica na tela do dispositivo e sobrevive a uma recarga do detalhe (por exemplo, um download que termina); sair da tela ou trocar de dispositivo cancela o ping.
- Sem permissão de leitura no IPAM, ou se a lista de IPs falhar, só a seção Ping avisa: localização, mapa e portas continuam.
- Rede: a mesma URL HTTPS já validada, com pin, hostname e sem redirect, como o resto. Timeout próprio de 60 s (`NetBoxClient.PING_TIMEOUT_MILLIS`), porque o plugin pinga dentro da requisição (contagem × timeout, mais o SSH do jump host). A resposta tem o mesmo limite de bytes das outras. O token nunca vai para log.
- **Escritas permitidas**: `NetBoxClient.isAllowed` deixa sair só GET, esse POST exato e, do login, o POST de `users/tokens/provision/` (só pelo cliente sem token da tela de login) e o DELETE de `users/tokens/<id>/` do token que o próprio app criou. Sem query. Qualquer outro método ou rota com escrita falha no código, antes de sair.
- Respostas: 200 → resultado; 403 → falta permissão (token só leitura); 404 com `ip_address` → IP não existe ou não é visível; outro 404 ou 405 → plugin ou rota `ping-now` ausente, e os botões somem com uma explicação; 503 → jump host fora; timeout ou rede → offline.
- **Token**: o técnico usa um único token, que pode ter escrita. Recomendado: um usuário NetBox com **view** no inventário (dcim, ipam e o netbox-map) e só **add** e **change** em *netbox_ping › Ping Result*, com token **Write enabled**. Com token só leitura, o ping mostra que falta permissão e o resto funciona.
- Testes: `PingNowTest` (`./gradlew :netbox:test`) contra o `FakeNetBox45` em HTTPS local.

### 4.9 Fotos de dispositivos e racks (NetBox 4.5)

- No detalhe de um dispositivo ou rack, **Adicionar foto** abre a câmera ou o seletor de fotos do Android. A câmera usa um arquivo temporário no cache privado, removido quando o app recebe o resultado. A galeria usa apenas o acesso à foto selecionada. Nenhuma permissão de armazenamento é necessária.
- O app aplica a orientação da imagem, reduz o lado maior para até 2048 px e gera um novo JPEG com qualidade 85, sem os metadados EXIF da origem. O limite de envio é 5 MiB. Um envio em andamento continua quando a tela gira. Uma falha de rede oferece nova tentativa manual e recarrega a lista para conferir se o NetBox já recebeu o anexo.
- A rota exata `POST /api/extras/image-attachments/` recebe `object_type` (`dcim.device` ou `dcim.rack`), `object_id` (ID do inventário), `name`, `description` e `image` em multipart. A lista usa GET na mesma rota, filtrado por tipo e ID. [Serializador v4.5.0](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/api/serializers_/attachments.py#L15-L35) · [Modelo v4.5.0](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/models/models.py#L662-L689) · [Filtros v4.5.0](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/filtersets.py#L459-L469)
- O app gera miniaturas a partir do campo `image` e abre cada uma em tela cheia. As imagens JPEG, PNG e WebP são lidas em memória, até 10 MiB por imagem, com limite de pixels, timeout, token da sessão e as mesmas regras HTTPS, pinagem e redirecionamento do inventário. No NetBox, use as permissões **view** e **add** de *Image Attachment* conforme o acesso necessário.
- O envio tem timeout próprio (escrita e leitura de 60 s, chamada de até 120 s) e roda no escopo da sessão: sair da tela não cancela o POST, só o logout. Se a foto inteira foi enviada e a resposta não veio (timeout, conexão cortada ou 504), o app lista os anexos do objeto uma vez: um anexo novo com a mesma referência aleatória no fim do nome confirma o envio e desativa o reenvio. Se a consulta falhar ou não encontrar uma correspondência, o app avisa "A foto pode já ter sido enviada". Ao tentar de novo, o app consulta todos os anexos do objeto pelo mesmo identificador. Só faz novo POST se a consulta funcionar e a referência estiver ausente. Se o NetBox ainda estiver concluindo o primeiro POST quando o GET retornar sem a referência, o reenvio ainda pode criar um anexo duplicado.
- As miniaturas e a tela cheia usam um cache em memória (LruCache, 1/8 da memória do app) só com os bitmaps já reduzidos, nunca os bytes originais. A tela cheia mostra a miniatura enquanto carrega a versão maior. O NetBox 4.5 não tem campo de miniatura, então cada original é baixado uma vez por tamanho; `image_width`/`image_height` servem para recusar, sem baixar, imagens acima do limite de pixels. O cache é esvaziado no logout e em outra sessão.
- Se o Android encerrar o app com a câmera aberta, o alvo e o nome do arquivo temporário ficam no estado salvo e a foto é retomada quando a câmera responde. A limpeza ao abrir o app só apaga capturas com mais de 1 h.
- A seção informa quando o NetBox está offline e desativa **Adicionar foto**. Uma fila offline de fotos fica para trabalho futuro.
- **Carimbo de identificação.** Antes do envio, uma prévia mostra a foto já carimbada: faixa semitransparente embaixo (no máximo ~20% da altura, fonte proporcional à resolução, com quebra de linha), uma chave **Carimbo nesta foto** e os botões **Enviar** e **Cancelar**. Em **Fotos** (na tela da conta), a chave **Carimbo** (ligada por padrão) e uma caixa por campo ficam salvas no aparelho.
  - Ligados por padrão: data e hora com fuso (`28/11/2026 18:45 (UTC-3)`), nome do dispositivo ou rack, site + facility, local, rack + posição em U (no rack, só o nome).
  - Desligados por padrão: patrimônio + número de série, tenant, técnico (usuário do NetBox; dado pessoal, LGPD) e coordenadas GPS.
  - A hora vem do EXIF `DateTimeOriginal`/`OffsetTimeOriginal`, lido antes da remoção e mostrada no fuso do aparelho. Sem data no EXIF (comum na galeria), a linha diz `Enviada em <agora>`. O GPS só entra se o usuário ligar e vem do EXIF da própria foto, sem permissão de localização. O arquivo enviado continua sem EXIF.
  - Campo sem valor é omitido. Os dados vêm do detalhe já carregado, sem requisição extra. O objeto `location` aninhado do NetBox 4.5 não traz os pais, então o carimbo mostra só o nome do local ([serializador](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/dcim/api/serializers_/sites.py#L82-L98)).
  - O anexo recebe `name` (até 50 caracteres, ex.: `SW-CORE-01 2026-11-28 18:45`) e `description` (até 200 caracteres, as linhas do carimbo), conforme o [modelo v4.5.0](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/models/models.py#L662-L689). Com o carimbo desligado na foto, vão o nome padrão `Foto de campo` e nenhuma descrição. Os campos opcionais ligados (técnico, GPS) também ficam visíveis no NetBox para quem pode ver o anexo.

## 5. Critérios de aceite (RFC §11)

Situação em 28/11/2026. "Teste JVM" = coberto por `./gradlew :core:test :netbox:test`. Nada foi executado em aparelho ou emulador ainda (o host de desenvolvimento é ARM e não roda AAPT2): todo item com tela depende dessa verificação.

| Critério | Situação | Evidência / o que falta |
|---|---|---|
| Buscar um dispositivo de exemplo por nome e por IP | Implementado | Teste JVM (`SearchPagingTest`, `NetBoxFieldRepositoryTest`); falta conferir na tela |
| Filtros de função e site restringem os resultados | Implementado | Teste JVM; falta conferir na tela |
| Detalhe mostra localização e conexões das interfaces | Implementado | Teste JVM (`deviceDetailHasPortsLocationAndPlanTile`); falta conferir na tela |
| Seguir uma conexão documentada até a ponta | Implementado | Teste JVM do trace (interfaces e pass-through `paths/`); falta conferir na tela |
| Cabo ausente aparece como **Connection not documented** | Implementado | Texto em `strings.xml`, porta sem cabo vem com `peerLabel` nulo (teste JVM); falta conferir na tela |
| Adicionar à **My work list**, marcar e remover | Implementado | Testes JVM da lista; falta conferir na tela |
| Nenhuma escrita no NetBox | Atendido | Cliente só faz `GET` (testes conferem método e cabeçalho) |
| Tarefa de exemplo sem navegar por páginas do NetBox | Falta verificar | Teste de uso em aparelho |
| Offline (modo avião): buscar por nome, IP e patrimônio e achar site, rack e U; abrir pela lista de racks | Implementado | Testes JVM offline (`offlineReadsComeFromTheStoreOneSiteAtATime`, contrato do `LocalStore`); falta em aparelho, com o `RoomLocalStore` |
| Resultados mostram a hora do último sync; fora dos sites baixados a mensagem fala só deles | Implementado | Textos `synced_at` e `find_no_results_offline`; falta conferir na tela |
| Refresh interrompido mantém a última cópia completa e a hora; lista de trabalho persiste após reiniciar offline | Implementado | Testes JVM (timeout no meio, cancelamento, lista persistida) e teste instrumentado pronto; falta rodar no emulador |
| Planta: abrir um AP pela busca → *View on map* abre o andar certo, com zoom e destaque | Implementado | Falta conferir na tela |
| Planta: drop leva ao patch panel e à porta | Implementado | Falta conferir na tela |
| Tela cheia esconde as barras e o botão de sair funciona | Falta verificar | Conferir em aparelho |
| Offline, a planta de um site baixado abre com a imagem de fundo | Implementado | Download e gravação com teste JVM (`PlanBackgroundDownloadTest`); a decodificação e o desenho só em aparelho |

## 6. Decisões de design
- **Tema escuro fixo**, pensado para salas técnicas com pouca luz e para reduzir reflexo.
- **Âmbar** indica "olhe aqui": seleção, ação principal e dado não documentado. **Verde** indica online ou verificado. **Violeta** é exclusivo de AP na planta.
- Alvos de toque de 44–52 dp ou mais. Marcadores pequenos da planta têm área de toque ampliada, para uso com luva.
- O que falta no NetBox aparece sempre **tracejado** e nunca como "livre" ou "sem uso".
