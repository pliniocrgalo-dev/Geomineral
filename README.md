# GeoMineral 1.0 — Android

Aplicativo Android para visualização cartográfica e análise preliminar de áreas minerárias.

## Recursos
- Mapa híbrido com imagem Esri World Imagery e camada de localidades/limites.
- Importação de KML e KMZ.
- Cálculo aproximado de área e perímetro.
- Consulta da camada pública de processos minerários da ANM na extensão visível do mapa.
- Identificação preliminar de interseções geométricas.

## Compilar
O GitHub Actions compila automaticamente o APK de depuração a cada push na branch main ou por execução manual em Actions. O APK fica disponível como artefato da execução.

## Limitações
A consulta cartográfica não certifica disponibilidade jurídica. A camada consultada, seus atributos e a quantidade de registros dependem do serviço público da ANM. Bibliotecas cartográficas e mapas são carregados de CDNs/serviços externos; é necessária conexão à internet.
