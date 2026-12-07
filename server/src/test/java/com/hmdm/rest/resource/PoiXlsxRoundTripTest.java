/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.rest.resource;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.util.IOUtils;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Date;

/**
 * Verifies the XLSX dependencies and the IOUtils copy overloads used by file downloads.
 * POI 5.5.1 keeps both overloads used here; see
 * https://poi.apache.org/apidocs/5.5/org/apache/poi/util/IOUtils.html.
 */
public class PoiXlsxRoundTripTest {

    @Test
    public void xlsxRoundTrip_preservesCellsAfterBothStreamCopyOverloads() throws IOException {
        byte[] workbookBytes = createWorkbook();

        ByteArrayOutputStream copiedWithoutLimit = new ByteArrayOutputStream();
        IOUtils.copy(new ByteArrayInputStream(workbookBytes), copiedWithoutLimit);
        Assert.assertArrayEquals(workbookBytes, copiedWithoutLimit.toByteArray());

        ByteArrayOutputStream inputWithTrailingBytes = new ByteArrayOutputStream();
        inputWithTrailingBytes.write(copiedWithoutLimit.toByteArray());
        inputWithTrailingBytes.write(new byte[] {1, 2, 3});
        ByteArrayOutputStream copiedWithLimit = new ByteArrayOutputStream();
        IOUtils.copy(new ByteArrayInputStream(inputWithTrailingBytes.toByteArray()), copiedWithLimit,
                copiedWithoutLimit.size());
        Assert.assertArrayEquals(workbookBytes, copiedWithLimit.toByteArray());

        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(copiedWithLimit.toByteArray()))) {
            Row row = workbook.getSheetAt(0).getRow(0);
            Assert.assertEquals("text", row.getCell(0).getStringCellValue());
            Assert.assertEquals(42.5D, row.getCell(1).getNumericCellValue(), 0.0D);

            Cell dateCell = row.getCell(2);
            Assert.assertTrue(DateUtil.isCellDateFormatted(dateCell));
            Assert.assertEquals(1577966400000L, dateCell.getDateCellValue().getTime());
        }
    }

    private byte[] createWorkbook() throws IOException {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet();
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue("text");
            row.createCell(1).setCellValue(42.5D);

            Cell dateCell = row.createCell(2);
            dateCell.setCellValue(new Date(1577966400000L));
            dateCell.setCellStyle(workbook.createCellStyle());
            dateCell.getCellStyle().setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd"));

            workbook.write(output);
            return output.toByteArray();
        }
    }
}
