package com.aniket.melodify.app.data.audiobook

/** Exact published model revisions; downloads cannot add entries to these lists. */
internal object PdfNativeModelSpecs {
    val indic = PdfModelInstallStore.Spec(
        "indictrans2", "e88c4f837dfbf2abecf239b5c89169dfa31580bb", "naklitechie/indictrans2-en-indic-dist-200M-ONNX-int8", listOf(
            PdfModelInstallStore.Asset("LICENSE", 1128L, "03070285be3aab2c5603737115bb71df3f7bbdf5"),
            PdfModelInstallStore.Asset("NOTICE.md", 1911L, "0724d4e5f3a18156dcf7e2ed3dcc1b2c46f86632"),
            PdfModelInstallStore.Asset("config.json", 1499L, "23f95e1cbfc51ebac2f2af105360660845e492b7"),
            PdfModelInstallStore.Asset("decoder_model.onnx", 142868773L, "6925537cbce0576431343b33d0239b7ad442c3dd86aefe0521d8c71d60941c41"),
            PdfModelInstallStore.Asset("decoder_with_past_model.onnx", 132902339L, "73d114343b59fcaa53f0909baf9ab5f13e11c4b0ce98d48404dd8b72d18ebfa1"),
            PdfModelInstallStore.Asset("dict.SRC.json", 645314L, "777afff23d0ca2c0f20c8c2ebac93ab5d9733e1e"),
            PdfModelInstallStore.Asset("dict.TGT.json", 3390440L, "c36097374f97737a662ce1d1dd011fe386198561"),
            PdfModelInstallStore.Asset("encoder_model.onnx", 75979645L, "65726fc70e7fe73bdec5ab922caf16fe92285efe2329965894ec8143a87153f0"),
            PdfModelInstallStore.Asset("generation_config.json", 163L, "66f32fdc370c301a8f91d8f93e1ba46440b2a537"),
            PdfModelInstallStore.Asset("model.SRC", 759425L, "3cedc5cbcc740369b76201942a0f096fec7287fee039b55bdb956f301235b914"),
            PdfModelInstallStore.Asset("model.TGT", 3256903L, "ac9257c8e76b8b607705b959cc3d075656ea33032f7a974e467b8941df6e98d4"),
        ),
    )

    val edge = PdfModelInstallStore.Spec(
        "mithi-edge", "7daa03162a35644293950c8db367d9690e9552ee", "Oomni/mithi-v1-edge", listOf(
            PdfModelInstallStore.Asset("onnx/bert.onnx.gz", 10513200L, "163c4b569cfa1c28bcd04a6a1f97a03906292c2f1d7781936b4b9334f7d9f35c"),
            PdfModelInstallStore.Asset("onnx/decoder.onnx.gz", 17829547L, "d6639c04b9a9c960d5b8af1158987bf3899d08ab99614b65ec7db81496e8d7b8"),
            PdfModelInstallStore.Asset("onnx/depth.bin.gz", 1032156L, "64553d52166a79379f9f09f34f6536277bef0bbe9cf72607f7c699ce92a19a66"),
            PdfModelInstallStore.Asset("onnx/depth.json", 8616L, "ca7c15442ab569feddf01fdeadf7c7105969da62"),
            PdfModelInstallStore.Asset("onnx/mithi.json", 832L, "542bcf81f0f69c9c55f12806e523ce86303f1074"),
            PdfModelInstallStore.Asset("onnx/old2new.npy.gz", 247546L, "6f4f5b925eecd742de74571f608ff9a3390c89cae0af30aa378190b04d317855"),
            PdfModelInstallStore.Asset("onnx/reader.onnx.gz", 2474726L, "27d8b298d8cf781d1b408bcd92a124819d41b07be5d1b1aed7a730b8a022035a"),
            PdfModelInstallStore.Asset("onnx/spiece.model.gz", 2238533L, "9c56eb78e7e3e7a1a6e9158b201538adc01b8805ed8441b1abfe2943daa95081"),
            PdfModelInstallStore.Asset("onnx/voices.json", 26751L, "ce990d7b6c54991181f81582098e6e504536978b"),
            PdfModelInstallStore.Asset("onnx/writer_kv.onnx.gz", 2824544L, "224023d18da48907ab1198b827798de31d442da1a8e1d05db78c012a0fe6cb8f"),
            PdfModelInstallStore.Asset("onnx/writer_mem.onnx.gz", 384181L, "f293561b49c6fac73cdf08e83397fc4d6b00a8a05b1d84104a7dac00f8c5416d"),
            PdfModelInstallStore.Asset("onnx/writer_step.onnx.gz", 3209770L, "d4120dee33b75217bf8517079dc288d73e70c86a2bb306adc3fec8ec2a69b2fb"),
            PdfModelInstallStore.Asset("LICENSE", 11357L, "261eeb9e9f8b2b4b0d119366dda99c6fd7d35c64"),
        ),
    )
    val pronunciation = PdfModelInstallStore.Spec(
        id = "mithi-pronunciation", revision = "dcdf741ae787846167245e7b6e78cc39735f689f",
        repo = "Oomni/mithi-v1-edge-demo", space = true, assets = listOf(
            PdfModelInstallStore.Asset("mithi_py.zip", 135234L, "31372ac7e714a9acc65cc2401cef6da96f0e8f8e78371bb41637c65e4479ef1b"),
            PdfModelInstallStore.Asset("espeak_g2p.mjs", 1913L, "295da3b36de81df971c456b0523117b7d0ef31710a5f2b4660759f40ceeeebca"),
            PdfModelInstallStore.Asset("vendor/espeak/espeak-ng.js", 833116L, "c5ee6ad2caa4d5b7510698a657abd8ff389ef8488ec584daded4527649f4daf6"),
            PdfModelInstallStore.Asset("vendor/espeak/espeak-ng.data", 1908951L, "ad1736596d8a9ca81bfbb3dc67b7132a284d6f86cfcef5a86c9a47463441c513"),
        ),
    )
}
