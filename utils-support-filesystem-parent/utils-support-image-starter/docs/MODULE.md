模块：utils-support-image-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-image-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Utils Support Image Starter - 图像处理模块
        该模块提供专业的功能支持和工具集成。
        主要特性：
        - 功能完整：提供完整的功能实现
        - 性能优化：高性能的实现方案
        - 稳定可靠：经过充分测试和验证
        - 文档完善：详细的使用文档和示例
        - 易于集成：简单的 API 和配置方式
        适用场景：
        - 企业级应用开发
        - 系统集成项目
        - 工具链构建
        - 第三方服务集成（utils-support-image-starter，utils-support-parent-starter/utils-support-filesystem-parent/utils-support-image-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 12 个接口、85 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.codec.image.ImageDecoder、com.chua.common.support.codec.image.ImageEncoder、com.chua.common.support.file.converter.ConvertFileSystem、com.chua.common.support.file.converter.ImageOperation、com.chua.common.support.file.FileSystem、com.chua.common.support.image.compression.DeflateEngine、com.chua.common.support.image.compression.ImageCompressor、com.chua.common.support.image.compression.PaletteQuantizer 等 12 项；消费 SPI：com.chua.common.support.codec.image.ImageEncoder、com.chua.common.support.file.converter.ImageOperation、com.chua.common.support.image.compression.DeflateEngine、com.chua.common.support.image.compression.PaletteQuantizer、ImageCompressor
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.codec.image.ImageDecoder（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.codec.image.ImageDecoder 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.codec.image.ImageEncoder（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.codec.image.ImageEncoder 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.file.converter.ConvertFileSystem（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.file.converter.ConvertFileSystem 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.file.converter.ImageOperation（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.file.converter.ImageOperation 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.file.FileSystem（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.file.FileSystem 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.image.compression.DeflateEngine（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.image.compression.DeflateEngine 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.image.compression.ImageCompressor（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.image.compression.ImageCompressor 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.image.compression.PaletteQuantizer（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.image.compression.PaletteQuantizer 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.image.filter.ImageFilter（54 个实现） | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.image.support.filter.AbstractImageFilter（15 个实现） | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.image.support.filter.AbstractImagePointFilter（1 个实现） | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImagePointFilter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.image.support.filter.ImageGaussianBlurFilter（1 个实现） | 支持 | META-INF/extensions/com.chua.image.support.filter.ImageGaussianBlurFilter 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.codec.image.ImageDecoder | turbojpeg | com.chua.image.support.turbojpeg.TurboJpegImageDecoder | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.codec.image.ImageDecoder 索引登记；本模块源码含实现类 |
| com.chua.common.support.codec.image.ImageEncoder | turbojpeg | com.chua.image.support.turbojpeg.TurboJpegImageEncoder | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.codec.image.ImageEncoder 索引登记；本模块源码含实现类 |
| com.chua.common.support.file.converter.ConvertFileSystem | java | com.chua.image.support.file.WebpConvertFileSystem | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.file.converter.ConvertFileSystem 索引登记；本模块源码含实现类 |
| com.chua.common.support.file.converter.ConvertFileSystem | - | com.chua.image.support.filesystem.ImageFormatConvertFileSystem | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.file.converter.ConvertFileSystem 索引登记；本模块源码含实现类 |
| com.chua.common.support.file.converter.ImageOperation | jdk | com.chua.image.support.operation.JdkImageOperation | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.file.converter.ImageOperation 索引登记；本模块源码含实现类 |
| com.chua.common.support.file.FileSystem | jpg | com.chua.image.support.filesystem.ImageReaderFileSystem | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.file.FileSystem 索引登记；本模块源码含实现类 |
| com.chua.common.support.file.FileSystem | jpg | com.chua.image.support.filesystem.ImageWriterFileSystem | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.file.FileSystem 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.compression.DeflateEngine | jdk | com.chua.image.support.compression.engine.JdkDeflateEngine | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.compression.DeflateEngine 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.compression.DeflateEngine | libdeflate | com.chua.image.support.compression.engine.LibDeflateEngine | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.compression.DeflateEngine 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.compression.ImageCompressor | tinypng | com.chua.image.support.compression.TinyPngImageCompressor | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.compression.ImageCompressor 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.compression.ImageCompressor | zippic | com.chua.image.support.compression.ZipicImageCompressor | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.compression.ImageCompressor 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.compression.ImageCompressor | zipic | com.chua.image.support.compression.ZipicImageCompressor | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.compression.ImageCompressor 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.compression.PaletteQuantizer | libimagequant | com.chua.image.support.compression.engine.ImageQuantQuantizer | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.compression.PaletteQuantizer 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.compression.PaletteQuantizer | median-cut | com.chua.image.support.compression.engine.MedianCutQuantizer | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.compression.PaletteQuantizer 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | anime | com.chua.image.support.filter.AnimeStyleImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | bsc | com.chua.image.support.filter.BscAdjustImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | clay | com.chua.image.support.filter.ClayStyleImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | comic | com.chua.image.support.filter.ComicImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | cyberpunk | com.chua.image.support.filter.CyberpunkImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | denoise | com.chua.image.support.filter.DenoiseImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | detailenhance | com.chua.image.support.filter.DetailEnhanceImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | faceenhance | com.chua.image.support.filter.FaceEnhanceImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | filmgrain | com.chua.image.support.filter.FilmGrainImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | ghibli-studio | com.chua.image.support.filter.GhibliStudioImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | glitch | com.chua.image.support.filter.GlitchImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | hdenhance | com.chua.image.support.filter.HDREnhanceImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | histeq | com.chua.image.support.filter.HistogramEqualizeImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | ice | com.chua.image.support.filter.IceImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | AntiAliasing | com.chua.image.support.filter.ImageAntiAliasingImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | Bin | com.chua.image.support.filter.ImageBinImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | Bright | com.chua.image.support.filter.ImageBrightImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | imageclient | com.chua.image.support.filter.ImageClientImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | FindEdge | com.chua.image.support.filter.ImageFindEdgeFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | gaussianBlur | com.chua.image.support.filter.ImageGaussianBlurFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | gray | com.chua.image.support.filter.ImageGrayImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | grayscale | com.chua.image.support.filter.ImageGrayscaleFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | mosaic | com.chua.image.support.filter.ImageMosaicFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | negative | com.chua.image.support.filter.ImageNegativeImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | OldFashion | com.chua.image.support.filter.ImageOldFashionImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | pixel | com.chua.image.support.filter.ImagePixelImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | sobel | com.chua.image.support.filter.ImageSobelFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | transparent | com.chua.image.support.filter.ImageTransparentFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | usm | com.chua.image.support.filter.ImageUsmFilterImage | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | inferno | com.chua.image.support.filter.InfernoImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | lama | com.chua.image.support.filter.lama.LaMaImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | laplace | com.chua.image.support.filter.LaplaceImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | lineart | com.chua.image.support.filter.LineArtImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | minecraft | com.chua.image.support.filter.MinecraftStyleImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | mosaic-art-circular | com.chua.image.support.filter.MosaicArtCircularImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | mosaic-art | com.chua.image.support.filter.MosaicArtImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | nightVision | com.chua.image.support.filter.NightVisionImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | oilpainting | com.chua.image.support.filter.OilPaintingImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | pencilsketch | com.chua.image.support.filter.PencilSketchImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | pixel-style | com.chua.image.support.filter.PixelStyleImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | popart | com.chua.image.support.filter.PopArtImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | retrotv | com.chua.image.support.filter.RetroTVImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | SepiaTone | com.chua.image.support.filter.SepiaToneImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | sharpen | com.chua.image.support.filter.SharpenImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | ghibli | com.chua.image.support.filter.StudioGhibliStyleImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | Sudoku | com.chua.image.support.filter.SudokuImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | thermal | com.chua.image.support.filter.ThermalImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | underwater | com.chua.image.support.filter.UnderwaterEnhancementFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | vangogh | com.chua.image.support.filter.VanGoghStyleImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | vignette | com.chua.image.support.filter.VignetteImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | watercolor | com.chua.image.support.filter.WatercolorImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | waterdroplet | com.chua.image.support.filter.WaterDropletImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | whitebalance | com.chua.image.support.filter.WhiteBalanceImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.image.filter.ImageFilter | xray | com.chua.image.support.filter.XRayImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.common.support.image.filter.ImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | bsc | com.chua.image.support.filter.BscAdjustImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | AntiAliasing | com.chua.image.support.filter.ImageAntiAliasingImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | Bin | com.chua.image.support.filter.ImageBinImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | Bright | com.chua.image.support.filter.ImageBrightImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | FindEdge | com.chua.image.support.filter.ImageFindEdgeFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | gaussianBlur | com.chua.image.support.filter.ImageGaussianBlurFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | gray | com.chua.image.support.filter.ImageGrayImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | mosaic | com.chua.image.support.filter.ImageMosaicFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | negative | com.chua.image.support.filter.ImageNegativeImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | OldFashion | com.chua.image.support.filter.ImageOldFashionImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | pixel | com.chua.image.support.filter.ImagePixelImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | sobel | com.chua.image.support.filter.ImageSobelFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | transparent | com.chua.image.support.filter.ImageTransparentFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | laplace | com.chua.image.support.filter.LaplaceImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImageFilter | Sudoku | com.chua.image.support.filter.SudokuImageFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.AbstractImagePointFilter | grayscale | com.chua.image.support.filter.ImageGrayscaleFilter | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.AbstractImagePointFilter 索引登记；本模块源码含实现类 |
| com.chua.image.support.filter.ImageGaussianBlurFilter | usm | com.chua.image.support.filter.ImageUsmFilterImage | utils-support-image-starter | 支持 | META-INF/extensions/com.chua.image.support.filter.ImageGaussianBlurFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.codec.image.ImageEncoder | - | -（消费） | utils-support-image-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-image-starter/src/main/java/com/chua/image/support/compression/AbstractImageCompressor.java |
| com.chua.common.support.file.converter.ImageOperation | - | -（消费） | utils-support-image-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-image-starter/src/main/java/com/chua/image/support/filesystem/ImageReaderFileSystem.java |
| com.chua.common.support.image.compression.DeflateEngine | - | -（消费） | utils-support-image-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-image-starter/src/main/java/com/chua/image/support/compression/engine/CompressionEngines.java |
| com.chua.common.support.image.compression.PaletteQuantizer | - | -（消费） | utils-support-image-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-image-starter/src/main/java/com/chua/image/support/compression/engine/CompressionEngines.java |
| ImageCompressor | - | -（消费） | utils-support-image-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-image-starter/src/main/java/com/chua/common/support/image/compression/ImageCompressor.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~P3C 逐文件深度审查修复 phnatom 配置类常量命名~~（2026-12-14，证据：light→LIGHT 同包 4 处引用同步、colour 零引用删除；全仓 rg 旧名残留 0；待模块编译输出回填）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- PNG 解码 ZipException 异常信息增强（原因：`PNGImageReader:1551` 仍直抛原始 ZipException，待换成更有意义的图像解码异常；前置：异常类型口径定版）
- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：ImageFormatConvertFileSystem、ImageReaderFileSystem、JdkImageOperation、TurboJpegImageDecoder、TurboJpegImageEncoder、WebpConvertFileSystem
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
