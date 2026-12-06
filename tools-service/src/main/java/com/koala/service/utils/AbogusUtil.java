package com.koala.service.utils;

import com.koala.data.models.abogus.AbogusDataModel;
import java.io.IOException;

/**
 * @author koala
 * @version 1.0
 * @date 2023/4/9 11:09
 * @description
 */
public class AbogusUtil {
    public static AbogusDataModel encrypt(String url) throws IOException {
        return NodeDouYinSigner.signAbogus(url);
    }
}
